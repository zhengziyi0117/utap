// uTap adds connection-aware SSL API events to the eCapture session.
package main

import (
	"archive/zip"
	"bytes"
	"container/heap"
	"debug/elf"
	_ "embed"
	"encoding/binary"
	"encoding/json"
	"flag"
	"fmt"
	"github.com/cilium/ebpf"
	"github.com/cilium/ebpf/perf"
	"github.com/cilium/ebpf/rlimit"
	"golang.org/x/sys/unix"
	"io"
	"os"
	"os/signal"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

//go:embed tls_bpf.o
var probeObject []byte

type tlsEvent struct {
	Started    bool   `json:"started"`
	Type       string `json:"type"`
	Time       uint64 `json:"time"`
	SSL        string `json:"ssl"`
	Generation uint64 `json:"generation"`
	Seq        uint64 `json:"seq"`
	PID        uint32 `json:"pid"`
	TID        uint32 `json:"tid"`
	UID        uint32 `json:"uid"`
	Read       bool   `json:"read"`
	Original   uint32 `json:"original"`
	Comm       string `json:"comm"`
	Data       []byte `json:"data"`
	Sni        string `json:"sni,omitempty"`
	Lost       uint64 `json:"lost,omitempty"`
}

func main() {
	owner := flag.Int("owner", 0, "eCapture PID")
	parent := flag.Int("parent", 0, "uTap PID")
	uid := flag.Uint("uid", 0, "capture only this UID")
	pid := flag.Uint("pid", 0, "capture only this PID")
	library := flag.String("library", "/apex/com.android.conscrypt/lib64/libssl.so", "system TLS library")
	apks := flag.String("apks", "", "target APK paths separated by colon")
	libdirs := flag.String("libdir", "", "target native library directories separated by colon")
	inventory := flag.Bool("inventory", false, "list pid uid cmdline")
	flag.Parse()
	if *inventory {
		listProcesses()
		return
	}
	cleanupStaleAdapters()
	_ = rlimit.RemoveMemlock()
	spec, err := ebpf.LoadCollectionSpecFromReader(bytes.NewReader(probeObject))
	if err != nil {
		fatal(err)
	}
	collection, err := ebpf.NewCollection(spec)
	if err != nil {
		fatal(err)
	}
	defer collection.Close()
	config := struct{ UID, PID uint32 }{uint32(*uid), uint32(*pid)}
	if err := collection.Maps["filter"].Put(uint32(0), config); err != nil {
		fatal(err)
	}
	reader, err := perf.NewReader(collection.Maps["events"], 2*1024*1024)
	if err != nil {
		fatal(err)
	}
	defer reader.Close()
	records := make(chan tlsEvent, 1024)
	go readEvents(reader, records)
	go writeEvents(records)
	b, err := os.ReadFile("/sys/bus/event_source/devices/uprobe/type")
	if err != nil {
		fatal(err)
	}
	typ, _ := strconv.ParseUint(strings.TrimSpace(string(b)), 10, 32)
	retbit := uint64(1)
	if b, e := os.ReadFile("/sys/bus/event_source/devices/uprobe/format/retprobe"); e == nil {
		if n, e := strconv.Atoi(strings.TrimSpace(strings.TrimPrefix(string(b), "config:"))); e == nil {
			retbit = 1 << n
		}
	}
	attached := map[string]bool{}
	type fileID struct{ dev, ino uint64 }
	seenFiles := map[fileID]bool{}
	payloadReady := false
	var fds []int
	defer func() {
		for _, fd := range fds {
			unix.Close(fd)
		}
	}()
	attach := func(path string) {
		if path == "" || attached[path] {
			return
		}
		var stat unix.Stat_t
		if unix.Stat(path, &stat) != nil {
			return
		}
		attached[path] = true
		// libdir and /proc/maps may name the same mapped inode through different paths.
		id := fileID{stat.Dev, stat.Ino}
		if seenFiles[id] {
			return
		}
		seenFiles[id] = true
		fds = append(fds, attachPath(path, uint32(typ), retbit, collection.Programs, &payloadReady)...)
	}
	attach(*library)
	for _, path := range strings.Split(*apks, ":") {
		attach(path)
	}
	for _, dir := range filepath.SplitList(*libdirs) {
		if dir == "" {
			continue
		}
		entries, err := os.ReadDir(dir)
		if err != nil {
			fmt.Fprintln(os.Stderr, "libdir", dir, err)
			continue
		}
		for _, entry := range entries {
			if !entry.IsDir() && strings.HasSuffix(entry.Name(), ".so") {
				attach(filepath.Join(dir, entry.Name()))
			}
		}
	}
	signals := make(chan os.Signal, 1)
	signal.Notify(signals, syscall.SIGINT, syscall.SIGTERM)
	fastPollUntil := time.Now().Add(10 * time.Second)
	first := true
	for {
		if _, e := os.Stat(fmt.Sprintf("/proc/%d", *owner)); e != nil {
			return
		}
		if *parent > 0 {
			if _, e := os.Stat(fmt.Sprintf("/proc/%d", *parent)); e != nil {
				unix.Kill(*owner, unix.SIGINT)
				return
			}
		}
		for path := range loadedLibraries(uint32(*uid)) {
			attach(path)
		}
		if first {
			if !payloadReady {
				fatal(fmt.Errorf("no paired TLS data probes attached"))
			}
			fmt.Fprintln(os.Stderr, "APK_PROBES_READY connection-aware uid=", *uid)
			first = false
		}
		interval := time.Second
		if time.Now().Before(fastPollUntil) {
			interval = 250 * time.Millisecond
		}
		select {
		case <-signals:
			return
		case <-time.After(interval):
		}
	}
}
func fatal(err error) { fmt.Fprintf(os.Stderr, "%+v\n", err); os.Exit(1) }
func readEvents(reader *perf.Reader, records chan<- tlsEvent) {
	for {
		record, err := reader.Read()
		if err != nil {
			return
		}
		if record.LostSamples > 0 {
			records <- tlsEvent{Type: "gap", Lost: record.LostSamples}
			continue
		}
		b := record.RawSample
		if len(b) < 72 {
			continue
		}
		n := int(binary.LittleEndian.Uint32(b[48:]))
		if n < 0 || n > len(b)-72 {
			continue
		}
		direction := binary.LittleEndian.Uint32(b[44:])
		e := tlsEvent{Type: "tls", Time: binary.LittleEndian.Uint64(b), SSL: fmt.Sprintf("%x", binary.LittleEndian.Uint64(b[8:])), Generation: binary.LittleEndian.Uint64(b[16:]), Seq: binary.LittleEndian.Uint64(b[24:]), PID: binary.LittleEndian.Uint32(b[32:]), TID: binary.LittleEndian.Uint32(b[36:]), UID: binary.LittleEndian.Uint32(b[40:]), Read: direction&1 != 0, Started: direction&2 != 0, Original: binary.LittleEndian.Uint32(b[52:]), Comm: strings.TrimRight(string(b[56:72]), "\x00")}
		if direction&4 != 0 {
			e.Type = "sni"
			e.Sni = string(b[72 : 72+n])
		} else {
			// Non-nil even for the empty payload of a failed user-memory copy.
			e.Data = append([]byte{}, b[72:72+n]...)
		}
		records <- e
	}
}

type tlsBatch struct {
	events []tlsEvent
	index  int
}
type tlsHeap []tlsBatch

func (h tlsHeap) Len() int { return len(h) }
func (h tlsHeap) Less(i, j int) bool {
	return h[i].events[h[i].index].Time < h[j].events[h[j].index].Time
}
func (h tlsHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *tlsHeap) Push(x any)   { *h = append(*h, x.(tlsBatch)) }
func (h *tlsHeap) Pop() any     { old := *h; x := old[len(old)-1]; *h = old[:len(old)-1]; return x }
func writeEvents(records <-chan tlsEvent) {
	// Perf is per CPU. Preserve each connection/direction sequence even when a CPU
	// buffer is drained after a newer event from another CPU. Bound gap waiting.
	type streamKey struct {
		pid        uint32
		ssl        string
		generation uint64
		read       bool
	}
	type serverName struct {
		name     string
		observed uint64
	}
	type stream struct {
		lastSeen time.Time
		sni      *serverName
		next     uint64
		pending  map[uint64]tlsEvent
		waiting  time.Time
	}
	streams := map[streamKey]*stream{}
	getStream := func(key streamKey) *stream {
		if state := streams[key]; state != nil {
			return state
		}
		peer := key
		peer.read = !key.read
		name := &serverName{}
		if opposite := streams[peer]; opposite != nil {
			name = opposite.sni
		}
		state := &stream{next: 1, pending: map[uint64]tlsEvent{}, sni: name}
		streams[key] = state
		return state
	}
	ticker := time.NewTicker(30 * time.Millisecond)
	defer ticker.Stop()
	encoder := json.NewEncoder(os.Stdout)
	for {
		select {
		case e := <-records:
			if e.Type == "gap" {
				if encoder.Encode(e) != nil {
					return
				}
				continue
			}
			state := getStream(streamKey{e.PID, e.SSL, e.Generation, e.Read})
			state.lastSeen = time.Now()
			if e.Type == "sni" {
				if e.Time >= state.sni.observed {
					state.sni.observed = e.Time
					state.sni.name = e.Sni
				}
				continue
			}
			if e.Seq >= state.next {
				state.pending[e.Seq] = e
			}
		case <-ticker.C:
			var groups [][]tlsEvent
			for key, state := range streams {
				var ready []tlsEvent
				for {
					if e, ok := state.pending[state.next]; ok {
						if e.Time >= state.sni.observed {
							e.Sni = state.sni.name
						}
						ready = append(ready, e)
						delete(state.pending, state.next)
						state.next++
						state.waiting = time.Time{}
						continue
					}
					if len(state.pending) == 0 {
						break
					}
					if state.waiting.IsZero() {
						state.waiting = time.Now()
					}
					if time.Since(state.waiting) < 250*time.Millisecond {
						break
					}
					minimum := uint64(^uint64(0))
					for seq := range state.pending {
						if seq < minimum {
							minimum = seq
						}
					}
					state.next = minimum
					state.waiting = time.Time{}
				}
				if len(ready) > 0 {
					groups = append(groups, ready)
				}
				// Empty old streams can be retired; generations remain unique.
				if len(streams) > 2048 && len(state.pending) == 0 && time.Since(state.lastSeen) > 60*time.Second {
					delete(streams, key)
				}
			}
			queue := &tlsHeap{}
			for _, group := range groups {
				heap.Push(queue, tlsBatch{events: group})
			}
			for queue.Len() > 0 {
				batch := heap.Pop(queue).(tlsBatch)
				if encoder.Encode(batch.events[batch.index]) != nil {
					return
				}
				batch.index++
				if batch.index < len(batch.events) {
					heap.Push(queue, batch)
				}
			}
		}
	}
}
func loadedLibraries(uid uint32) map[string]bool {
	out := map[string]bool{}
	dirs, _ := os.ReadDir("/proc")
	for _, d := range dirs {
		if _, e := strconv.Atoi(d.Name()); e != nil {
			continue
		}
		if uid > 0 {
			b, e := os.ReadFile("/proc/" + d.Name() + "/status")
			if e != nil {
				continue
			}
			matched := false
			for _, l := range strings.Split(string(b), "\n") {
				if strings.HasPrefix(l, "Uid:") {
					f := strings.Fields(l)
					if len(f) > 1 {
						n, _ := strconv.ParseUint(f[1], 10, 32)
						matched = uint32(n) == uid
					}
				}
			}
			if !matched {
				continue
			}
		}
		b, e := os.ReadFile("/proc/" + d.Name() + "/maps")
		if e != nil {
			continue
		}
		for _, line := range strings.Split(string(b), "\n") {
			f := strings.Fields(line)
			if len(f) < 6 || !strings.Contains(f[1], "x") {
				continue
			}
			path := f[len(f)-1]
			if strings.HasPrefix(path, "/") && (strings.HasSuffix(path, ".so") || (strings.HasSuffix(path, ".apk") && strings.HasPrefix(path, "/data/app/"))) {
				out[path] = true
			}
		}
	}
	return out
}
func attachPath(path string, typ uint32, retbit uint64, programs map[string]*ebpf.Program, payloadReady *bool) []int {
	f, err := os.Open(path)
	if err != nil {
		return nil
	}
	defer f.Close()
	var fds []int
	if strings.HasSuffix(path, ".apk") {
		stat, err := f.Stat()
		if err != nil {
			return nil
		}
		z, err := zip.NewReader(f, stat.Size())
		if err != nil {
			return nil
		}
		for _, entry := range z.File {
			if entry.Method != zip.Store || !strings.HasPrefix(entry.Name, "lib/arm64-v8a/") || !strings.HasSuffix(entry.Name, ".so") {
				continue
			}
			offset, err := entry.DataOffset()
			if err != nil {
				continue
			}
			fds = append(fds, attachELF(path, entry.Name, uint64(offset), io.NewSectionReader(f, offset, int64(entry.UncompressedSize64)), typ, retbit, programs, payloadReady)...)
		}
	} else {
		fds = append(fds, attachELF(path, "", 0, f, typ, retbit, programs, payloadReady)...)
	}
	return fds
}
func attachELF(path, name string, base uint64, r io.ReaderAt, typ uint32, retbit uint64, programs map[string]*ebpf.Program, payloadReady *bool) []int {
	ef, err := elf.NewFile(r)
	if err != nil {
		return nil
	}
	defer ef.Close()
	if ef.Machine != elf.EM_AARCH64 {
		return nil
	}
	syms, err := ef.DynamicSymbols()
	if err != nil {
		return nil
	}
	var fds []int
	for _, sym := range syms {
		kind := ""
		switch sym.Name {
		case "SSL_read":
			kind = "read"
		case "SSL_write":
			kind = "write"
		case "SSL_read_ex":
			kind = "read_ex"
		case "SSL_write_ex":
			kind = "write_ex"
		case "SSL_set_tlsext_host_name":
			kind = "sni"
		case "SSL_ctrl":
			kind = "ctrl"
		case "SSL_new":
			kind = "new"
		case "SSL_free":
			kind = "free"
		}
		if kind == "" || sym.Section == elf.SHN_UNDEF || sym.Value == 0 {
			continue
		}
		var offset uint64
		found := false
		for _, seg := range ef.Progs {
			if seg.Type == elf.PT_LOAD && seg.Flags&elf.PF_X != 0 && sym.Value >= seg.Vaddr && sym.Value < seg.Vaddr+seg.Filesz {
				offset = base + sym.Value - seg.Vaddr + seg.Off
				found = true
				break
			}
		}
		if !found {
			continue
		}
		keys := []string{"enter_" + kind, "leave_" + strings.TrimSuffix(kind, "_ex")}
		if kind == "sni" || kind == "ctrl" {
			keys = []string{"enter_" + kind}
		}
		if kind == "new" {
			keys = []string{"new_ssl"}
		}
		if kind == "free" {
			keys = []string{"free_ssl"}
		}
		entryAttached := false
		for index, key := range keys {
			config := uint64(0)
			if index == 1 || kind == "new" {
				config = retbit
			}
			program := programs[key]
			if program == nil {
				continue
			}
			count := 0
			pathBytes, _ := unix.BytePtrFromString(path)
			for _, cpu := range onlineCPUs() {
				attr := unix.PerfEventAttr{Type: typ, Size: uint32(unsafe.Sizeof(unix.PerfEventAttr{})), Config: config, Sample: 1, Wakeup: 1, Ext1: uint64(uintptr(unsafe.Pointer(pathBytes))), Ext2: offset, Bits: unix.PerfBitDisabled}
				fd, err := unix.PerfEventOpen(&attr, -1, cpu, -1, unix.PERF_FLAG_FD_CLOEXEC)
				runtime.KeepAlive(pathBytes)
				if err != nil {
					fmt.Fprintln(os.Stderr, "attach", key, err)
					break
				}
				if err = unix.IoctlSetInt(fd, unix.PERF_EVENT_IOC_SET_BPF, program.FD()); err == nil {
					err = unix.IoctlSetInt(fd, unix.PERF_EVENT_IOC_ENABLE, 0)
				}
				if err != nil {
					unix.Close(fd)
					fmt.Fprintln(os.Stderr, "bind", key, err)
					break
				}
				fds = append(fds, fd)
				count++
			}
			if count > 0 {
				if index == 0 {
					entryAttached = true
				} else if entryAttached {
					*payloadReady = true
				}
				fmt.Fprintln(os.Stderr, "ATTACHED", path, name, key, fmt.Sprintf("%#x", offset), "cpus", count)
			}
		}
	}
	return fds
}
func onlineCPUs() []int {
	b, e := os.ReadFile("/sys/devices/system/cpu/online")
	if e != nil {
		return []int{0}
	}
	var out []int
	for _, part := range strings.Split(strings.TrimSpace(string(b)), ",") {
		r := strings.Split(part, "-")
		first, _ := strconv.Atoi(r[0])
		last := first
		if len(r) > 1 {
			last, _ = strconv.Atoi(r[1])
		}
		for i := first; i <= last; i++ {
			out = append(out, i)
		}
	}
	return out
}

// The app owns one capture session. Retire previous adapter instances left by APK replacement.
func cleanupStaleAdapters() {
	dirs, _ := os.ReadDir("/proc")
	for _, d := range dirs {
		pid, e := strconv.Atoi(d.Name())
		if e != nil || pid == os.Getpid() {
			continue
		}
		b, e := os.ReadFile("/proc/" + d.Name() + "/cmdline")
		if e != nil {
			continue
		}
		args := strings.Split(string(b), "\x00")
		if len(args) > 0 && (strings.Contains(args[0], "/dev.utap-") || strings.Contains(args[0], "/dev.netguard-")) && strings.HasSuffix(args[0], "/libapkprobes.so") {
			unix.Kill(pid, unix.SIGTERM)
		}
	}
}
func listProcesses() {
	type row struct {
		PID int    `json:"pid"`
		UID int    `json:"uid"`
		Cmd string `json:"cmd"`
	}
	rows := []row{}
	dirs, _ := os.ReadDir("/proc")
	for _, d := range dirs {
		pid, e := strconv.Atoi(d.Name())
		if e != nil {
			continue
		}
		b, e := os.ReadFile("/proc/" + d.Name() + "/status")
		if e != nil {
			continue
		}
		uid := -1
		for _, l := range strings.Split(string(b), "\n") {
			if strings.HasPrefix(l, "Uid:") {
				f := strings.Fields(l)
				if len(f) > 1 {
					uid, _ = strconv.Atoi(f[1])
				}
			}
		}
		cmd, e := os.ReadFile("/proc/" + d.Name() + "/cmdline")
		if e == nil {
			rows = append(rows, row{pid, uid, strings.Split(string(cmd), "\x00")[0]})
		}
	}
	json.NewEncoder(os.Stdout).Encode(rows)
}
