package main

import (
	"bytes"
	"debug/elf"
	"encoding/binary"
	"testing"

	"github.com/cilium/ebpf"
)

func TestIsSharedLibrary(t *testing.T) {
	cases := []struct {
		path string
		want bool
	}{
		{"libssl.so", true},
		{"/apex/com.android.conscrypt/lib64/libssl.so", true},
		{"libssl.so.3", true},
		{"/data/data/com.termux/files/usr/lib/libssl.so.3", true},
		{"libssl.so.1.1", true},
		{"libcrypto.so.1.0.2", true},
		{"lib/arm64-v8a/libssl.so.3", true},
		{"libfoo.so.bak", false},
		{"libfoo.so.", false},
		{".so.3", false},
		{"libfoo.so..1", false},
		{"libfoo.so.1.", false},
		{"libfoo.so..1.2", false},
		{"libfoo.so.3a", false},
		{"base.apk", false},
		{"", false},
	}
	for _, tc := range cases {
		if got := isSharedLibrary(tc.path); got != tc.want {
			t.Errorf("isSharedLibrary(%q) = %v, want %v", tc.path, got, tc.want)
		}
	}
}

func TestParseMapsLibraryPath(t *testing.T) {
	cases := []struct {
		name string
		line string
		want string
	}{
		{
			name: "normal system .so",
			line: "7a100000-7a120000 r-xp 00000000 fe:01 1234 /apex/com.android.conscrypt/lib64/libssl.so",
			want: "/apex/com.android.conscrypt/lib64/libssl.so",
		},
		{
			name: "termux versioned libssl.so.3",
			line: "7b100000-7b180000 r-xp 00000000 fe:05 4567   /data/data/com.termux/files/usr/lib/libssl.so.3",
			want: "/data/data/com.termux/files/usr/lib/libssl.so.3",
		},
		{
			name: "path containing spaces",
			line: "7c100000-7c180000 r-xp 00000000 fe:05 4568 /data/data/com.example/app lib/libssl.so.1.1",
			want: "/data/data/com.example/app lib/libssl.so.1.1",
		},
		{
			name: "non-executable mapping rejected",
			line: "7d100000-7d180000 r--p 00000000 fe:05 4569 /data/data/com.termux/files/usr/lib/libssl.so.3",
			want: "",
		},
		{
			name: "deleted mapping rejected",
			line: "7e100000-7e180000 r-xp 00000000 fe:05 4570 /data/data/com.termux/files/usr/lib/libssl.so.3 (deleted)",
			want: "",
		},
		{
			name: "data app apk accepted",
			line: "7f100000-7f180000 r-xp 00000000 fe:05 4571 /data/app/~~abc/com.example-1/base.apk",
			want: "/data/app/~~abc/com.example-1/base.apk",
		},
		{
			name: "data user plugin apk accepted",
			line: "80100000-80180000 r-xp 00000000 fe:05 4572 /data/user/0/com.example/plugins/plugin.apk",
			want: "/data/user/0/com.example/plugins/plugin.apk",
		},
		{
			name: "data data hotfix apk accepted",
			line: "81100000-81180000 r-xp 00000000 fe:05 4573 /data/data/com.example/files/hotfix.apk",
			want: "/data/data/com.example/files/hotfix.apk",
		},
		{
			name: "data user_de apk accepted",
			line: "82100000-82180000 r-xp 00000000 fe:05 4574 /data/user_de/0/com.example/files/mod.apk",
			want: "/data/user_de/0/com.example/files/mod.apk",
		},
		{
			name: "system product apk rejected",
			line: "83100000-83180000 r-xp 00000000 fe:05 4575 /product/app/WebViewGoogle/WebView.apk",
			want: "",
		},
		{
			name: "non-absolute path rejected",
			line: "84100000-84180000 r-xp 00000000 00:00 0 [vdso]",
			want: "",
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if got := parseMapsLibraryPath(tc.line); got != tc.want {
				t.Errorf("parseMapsLibraryPath(%q) = %q, want %q", tc.line, got, tc.want)
			}
		})
	}
}

type testSymSpec struct {
	name  string
	value uint64
	shndx uint16
	bind  elf.SymBind
	typ   elf.SymType
}

// buildMinimalAArch64ELF creates a minimal 64-bit little-endian EM_AARCH64 ELF
// with an executable PT_LOAD (.text at file offset 0x1000, vaddr 0x1000, size 0x1000),
// a non-executable .rodata section (file offset 0x2000, vaddr 0x2000, size 0x100),
// and optional .dynsym / .symtab tables.
func buildMinimalAArch64ELF(t *testing.T, dynSyms, symtabSyms []testSymSpec) []byte {
	t.Helper()
	var buf bytes.Buffer
	align := func(n int) {
		for buf.Len()%n != 0 {
			buf.WriteByte(0)
		}
	}
	putBytes := func(b []byte) uint64 {
		off := uint64(buf.Len())
		buf.Write(b)
		return off
	}
	encodeSymtab := func(specs []testSymSpec) (symData, strData []byte) {
		var str bytes.Buffer
		str.WriteByte(0) // index 0 empty string
		var syms bytes.Buffer
		// STN_UNDEF null symbol
		_ = binary.Write(&syms, binary.LittleEndian, elf.Sym64{})
		for _, s := range specs {
			nameOff := uint32(str.Len())
			str.WriteString(s.name)
			str.WriteByte(0)
			info := elf.ST_INFO(s.bind, s.typ)
			_ = binary.Write(&syms, binary.LittleEndian, elf.Sym64{
				Name:  nameOff,
				Info:  info,
				Shndx: s.shndx,
				Value: s.value,
				Size:  16,
			})
		}
		return syms.Bytes(), str.Bytes()
	}

	const (
		ehdrSize = 64
		phdrSize = 56
		shdrSize = 64
	)
	// Reserve space for Ehdr + 1 Phdr.
	buf.Write(make([]byte, ehdrSize+phdrSize))
	// Pad to 0x1000 for .text.
	buf.Write(make([]byte, 0x1000-buf.Len()))
	textOff := putBytes(make([]byte, 0x1000))
	rodataOff := putBytes(make([]byte, 0x100))

	type secEntry struct {
		name      string
		typ       elf.SectionType
		flags     elf.SectionFlag
		addr      uint64
		off       uint64
		size      uint64
		link      uint32
		info      uint32
		addralign uint64
		entsize   uint64
	}
	sections := []secEntry{
		{}, // SHN_UNDEF (0)
		{name: ".text", typ: elf.SHT_PROGBITS, flags: elf.SHF_ALLOC | elf.SHF_EXECINSTR, addr: 0x1000, off: textOff, size: 0x1000, addralign: 16},     // 1
		{name: ".rodata", typ: elf.SHT_PROGBITS, flags: elf.SHF_ALLOC, addr: 0x2000, off: rodataOff, size: 0x100, addralign: 8},                         // 2
	}
	if len(dynSyms) > 0 {
		symBytes, strBytes := encodeSymtab(dynSyms)
		align(8)
		symOff := putBytes(symBytes)
		strOff := putBytes(strBytes)
		symIdx := uint32(len(sections))
		sections = append(sections,
			secEntry{name: ".dynsym", typ: elf.SHT_DYNSYM, flags: elf.SHF_ALLOC, off: symOff, size: uint64(len(symBytes)), link: symIdx + 1, info: 1, addralign: 8, entsize: 24},
			secEntry{name: ".dynstr", typ: elf.SHT_STRTAB, flags: elf.SHF_ALLOC, off: strOff, size: uint64(len(strBytes)), addralign: 1},
		)
	}
	if len(symtabSyms) > 0 {
		symBytes, strBytes := encodeSymtab(symtabSyms)
		align(8)
		symOff := putBytes(symBytes)
		strOff := putBytes(strBytes)
		symIdx := uint32(len(sections))
		sections = append(sections,
			secEntry{name: ".symtab", typ: elf.SHT_SYMTAB, off: symOff, size: uint64(len(symBytes)), link: symIdx + 1, info: 1, addralign: 8, entsize: 24},
			secEntry{name: ".strtab", typ: elf.SHT_STRTAB, off: strOff, size: uint64(len(strBytes)), addralign: 1},
		)
	}

	// Build .shstrtab
	var shstr bytes.Buffer
	shstr.WriteByte(0)
	nameOffsets := make([]uint32, len(sections))
	for i := 1; i < len(sections); i++ {
		nameOffsets[i] = uint32(shstr.Len())
		shstr.WriteString(sections[i].name)
		shstr.WriteByte(0)
	}
	shstrIdx := uint16(len(sections))
	shstrOff := putBytes(shstr.Bytes())
	sections = append(sections, secEntry{name: ".shstrtab", typ: elf.SHT_STRTAB, off: shstrOff, size: uint64(shstr.Len()), addralign: 1})
	nameOffsets = append(nameOffsets, uint32(shstr.Len())) // unused placeholder fixed below

	// Fix .shstrtab name offset cleanly by rebuilding with .shstrtab included.
	shstr.Reset()
	shstr.WriteByte(0)
	for i := 1; i < len(sections); i++ {
		nameOffsets[i] = uint32(shstr.Len())
		shstr.WriteString(sections[i].name)
		shstr.WriteByte(0)
	}
	buf.Truncate(int(shstrOff))
	shstrOff = putBytes(shstr.Bytes())
	sections[shstrIdx].off = shstrOff
	sections[shstrIdx].size = uint64(shstr.Len())

	align(8)
	shoff := uint64(buf.Len())
	for i, s := range sections {
		_ = binary.Write(&buf, binary.LittleEndian, elf.Section64{
			Name:      nameOffsets[i],
			Type:      uint32(s.typ),
			Flags:     uint64(s.flags),
			Addr:      s.addr,
			Off:       s.off,
			Size:      s.size,
			Link:      s.link,
			Info:      s.info,
			Addralign: s.addralign,
			Entsize:   s.entsize,
		})
	}

	raw := buf.Bytes()
	var ehdr elf.Header64
	copy(ehdr.Ident[:], []byte{0x7f, 'E', 'L', 'F', byte(elf.ELFCLASS64), byte(elf.ELFDATA2LSB), byte(elf.EV_CURRENT)})
	ehdr.Type = uint16(elf.ET_DYN)
	ehdr.Machine = uint16(elf.EM_AARCH64)
	ehdr.Version = uint32(elf.EV_CURRENT)
	ehdr.Phoff = ehdrSize
	ehdr.Shoff = shoff
	ehdr.Ehsize = ehdrSize
	ehdr.Phentsize = phdrSize
	ehdr.Phnum = 1
	ehdr.Shentsize = shdrSize
	ehdr.Shnum = uint16(len(sections))
	ehdr.Shstrndx = shstrIdx
	var hdrBuf bytes.Buffer
	_ = binary.Write(&hdrBuf, binary.LittleEndian, ehdr)
	copy(raw[0:ehdrSize], hdrBuf.Bytes())

	var phdr elf.Prog64
	phdr.Type = uint32(elf.PT_LOAD)
	phdr.Flags = uint32(elf.PF_R | elf.PF_X)
	phdr.Off = 0x1000
	phdr.Vaddr = 0x1000
	phdr.Paddr = 0x1000
	phdr.Filesz = 0x1000
	phdr.Memsz = 0x1000
	phdr.Align = 0x1000
	var phdrBuf bytes.Buffer
	_ = binary.Write(&phdrBuf, binary.LittleEndian, phdr)
	copy(raw[ehdrSize:ehdrSize+phdrSize], phdrBuf.Bytes())

	return raw
}

func TestCollectSSLProbes(t *testing.T) {
	t.Run("merges dynsym and symtab with deduplication and filters invalid symbols", func(t *testing.T) {
		dyn := []testSymSpec{
			{name: "SSL_read", value: 0x1100, shndx: 1, bind: elf.STB_GLOBAL, typ: elf.STT_FUNC},
			{name: "SSL_write", value: 0, shndx: uint16(elf.SHN_UNDEF), bind: elf.STB_GLOBAL, typ: elf.STT_FUNC},
			{name: "SSL_ctrl", value: 0x2010, shndx: 2, bind: elf.STB_GLOBAL, typ: elf.STT_OBJECT}, // non-executable segment
			{name: "unrelated", value: 0x1200, shndx: 1, bind: elf.STB_GLOBAL, typ: elf.STT_FUNC},
		}
		sym := []testSymSpec{
			{name: "SSL_read", value: 0x1100, shndx: 1, bind: elf.STB_GLOBAL, typ: elf.STT_FUNC}, // duplicate
			{name: "SSL_write", value: 0x1300, shndx: 1, bind: elf.STB_LOCAL, typ: elf.STT_FUNC}, // only in .symtab
			{name: "SSL_new", value: 0x1400, shndx: 1, bind: elf.STB_LOCAL, typ: elf.STT_FUNC},
		}
		data := buildMinimalAArch64ELF(t, dyn, sym)
		ef, err := elf.NewFile(bytes.NewReader(data))
		if err != nil {
			t.Fatalf("elf.NewFile: %v", err)
		}
		defer ef.Close()

		got := collectSSLProbes(ef, 0x4000)
		want := []sslProbe{
			{kind: "read", offset: 0x5100},
			{kind: "write", offset: 0x5300},
			{kind: "new", offset: 0x5400},
		}
		if len(got) != len(want) {
			t.Fatalf("collectSSLProbes len = %d (%+v), want %d (%+v)", len(got), got, len(want), want)
		}
		for i := range want {
			if got[i] != want[i] {
				t.Errorf("probe[%d] = %+v, want %+v", i, got[i], want[i])
			}
		}
	})

	t.Run("discovers probes from symtab only when dynsym is absent", func(t *testing.T) {
		sym := []testSymSpec{
			{name: "SSL_read_ex", value: 0x1050, shndx: 1, bind: elf.STB_LOCAL, typ: elf.STT_FUNC},
			{name: "SSL_free", value: 0x1080, shndx: 1, bind: elf.STB_LOCAL, typ: elf.STT_FUNC},
		}
		data := buildMinimalAArch64ELF(t, nil, sym)
		ef, err := elf.NewFile(bytes.NewReader(data))
		if err != nil {
			t.Fatalf("elf.NewFile: %v", err)
		}
		defer ef.Close()

		got := collectSSLProbes(ef, 0)
		want := []sslProbe{
			{kind: "read_ex", offset: 0x1050},
			{kind: "free", offset: 0x1080},
		}
		if len(got) != len(want) {
			t.Fatalf("collectSSLProbes len = %d (%+v), want %d (%+v)", len(got), got, len(want), want)
		}
		for i := range want {
			if got[i] != want[i] {
				t.Errorf("probe[%d] = %+v, want %+v", i, got[i], want[i])
			}
		}
	})

	t.Run("discovers SSL_set_fd, SSL_set_rfd, and SSL_set_wfd as fd probes", func(t *testing.T) {
		dyn := []testSymSpec{
			{name: "SSL_set_fd", value: 0x1120, shndx: 1, bind: elf.STB_GLOBAL, typ: elf.STT_FUNC},
			{name: "SSL_set_rfd", value: 0x1140, shndx: 1, bind: elf.STB_GLOBAL, typ: elf.STT_FUNC},
			{name: "SSL_set_wfd", value: 0x1160, shndx: 1, bind: elf.STB_GLOBAL, typ: elf.STT_FUNC},
		}
		data := buildMinimalAArch64ELF(t, dyn, nil)
		ef, err := elf.NewFile(bytes.NewReader(data))
		if err != nil {
			t.Fatalf("elf.NewFile: %v", err)
		}
		defer ef.Close()
		got := collectSSLProbes(ef, 0)
		want := []sslProbe{
			{kind: "fd", offset: 0x1120},
			{kind: "fd", offset: 0x1140},
			{kind: "fd", offset: 0x1160},
		}
		if len(got) != len(want) {
			t.Fatalf("collectSSLProbes len = %d (%+v), want %d (%+v)", len(got), got, len(want), want)
		}
		for i := range want {
			if got[i] != want[i] {
				t.Errorf("probe[%d] = %+v, want %+v", i, got[i], want[i])
			}
		}
	})

	t.Run("discovers SSL_write_early_data as write_ex probe", func(t *testing.T) {
		dyn := []testSymSpec{
			{name: "SSL_write_early_data", value: 0x1180, shndx: 1, bind: elf.STB_GLOBAL, typ: elf.STT_FUNC},
		}
		data := buildMinimalAArch64ELF(t, dyn, nil)
		ef, err := elf.NewFile(bytes.NewReader(data))
		if err != nil {
			t.Fatalf("elf.NewFile: %v", err)
		}
		defer ef.Close()
		got := collectSSLProbes(ef, 0)
		want := []sslProbe{{kind: "write_ex", offset: 0x1180}}
		if len(got) != 1 || got[0] != want[0] {
			t.Fatalf("collectSSLProbes = %+v, want %+v", got, want)
		}
	})
}

func TestProcNetPeerParsing(t *testing.T) {
	addrCases := []struct {
		hex  string
		ipv6 bool
		want string
	}{
		{"0100007F:01BB", false, "127.0.0.1:443"},
		{"F39342AC:01BB", false, "172.66.147.243:443"},
		{"00000000:0000", false, ""},
		{"00000000:01BB", false, ""},
		{"0000000000000000FFFF0000F39342AC:01BB", true, "172.66.147.243:443"},
		{"B80D0120000000000000000001000000:01BB", true, "[2001:db8::1]:443"},
		{"00000000000000000000000000000000:01BB", true, ""},
		{"invalid", false, ""},
	}
	for _, tc := range addrCases {
		if got := parseProcNetAddr(tc.hex, tc.ipv6); got != tc.want {
			t.Errorf("parseProcNetAddr(%q, %v) = %q, want %q", tc.hex, tc.ipv6, got, tc.want)
		}
	}

	tcpTable := `  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 0F02000A:C350 F39342AC:01BB 01 00000000:00000000 00:00000000 00000000 10096 0 11111 1 0 0 0 0
   1: 0F02000A:C351 F39342AC:01BB 02 00000000:00000000 00:00000000 00000000 10096 0 22222 1 0 0 0 0
   2: 0F02000A:C352 F39342AC:01BB 08 00000000:00000000 00:00000000 00000000 10096 0 33333 1 0 0 0 0
   3: 00000000:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000 10096 0 44444 1 0 0 0 0
   4: 0F02000A:C353 F39342AC:01BB 01 00000000:00000000 00:00000000 00000000 10096 0 0 1 0 0 0 0`
	inodes := parseProcNetInodes(tcpTable, false)
	if inodes["11111"] != "172.66.147.243:443" || inodes["22222"] != "172.66.147.243:443" || inodes["33333"] != "172.66.147.243:443" {
		t.Fatalf("unexpected parsed inodes: %+v", inodes)
	}
	if _, ok := inodes["44444"]; ok {
		t.Errorf("LISTEN socket should be ignored: %+v", inodes)
	}
	if _, ok := inodes["0"]; ok {
		t.Errorf("zero inode should be ignored: %+v", inodes)
	}
	estab := parseProcNetEstablishedInodes(tcpTable, false)
	if len(estab) != 1 || estab["11111"] != "172.66.147.243:443" {
		t.Fatalf("unexpected established inodes: %+v", estab)
	}

	if !isLoopbackPeer("127.0.0.1:443") || !isLoopbackPeer("[::1]:443") || isLoopbackPeer("172.66.147.243:443") {
		t.Errorf("isLoopbackPeer misclassified peer")
	}
}

func TestFormatReadFailDiag(t *testing.T) {
	makeEvent := func(dir uint32, pid uint32, addr uint64, errno int64, size uint32) []byte {
		b := make([]byte, 72)
		binary.LittleEndian.PutUint64(b[16:], addr)
		binary.LittleEndian.PutUint64(b[24:], uint64(errno))
		binary.LittleEndian.PutUint32(b[32:], pid)
		binary.LittleEndian.PutUint32(b[44:], dir)
		binary.LittleEndian.PutUint32(b[52:], size)
		return b
	}

	if msg, ok := formatReadFailDiag(makeEvent(0, 1234, 0x100, 1, 829)); ok || msg != "" {
		t.Fatalf("normal write event misclassified as diag: ok=%v msg=%q", ok, msg)
	}
	if msg, ok := formatReadFailDiag(makeEvent(16, 4321, 0xb400007a12345678, -14, 829)); !ok {
		t.Fatalf("write diag event not detected")
	} else if want := "READ_FAIL dir=write pid=4321 size=829 err=-14 addr=0xb400007a12345678"; msg != want {
		t.Fatalf("write diag = %q, want %q", msg, want)
	}
	if msg, ok := formatReadFailDiag(makeEvent(17, 9999, 0x0000007b00001000, -14, 64)); !ok {
		t.Fatalf("read diag event not detected")
	} else if want := "READ_FAIL dir=read pid=9999 size=64 err=-14 addr=0x0000007b00001000"; msg != want {
		t.Fatalf("read diag = %q, want %q", msg, want)
	}
}

func TestEmbeddedBPFSpecValid(t *testing.T) {
	spec, err := ebpf.LoadCollectionSpecFromReader(bytes.NewReader(probeObject))
	if err != nil {
		t.Fatalf("LoadCollectionSpecFromReader failed: %v", err)
	}
	for _, mapName := range []string{"reads", "writes", "connections", "filter", "scratch", "events"} {
		if spec.Maps[mapName] == nil {
			t.Errorf("missing expected BPF map %q", mapName)
		}
	}
	for _, progName := range []string{
		"enter_sni", "enter_ctrl", "enter_fd",
		"enter_read", "leave_read", "enter_write", "leave_write",
		"enter_read_ex", "enter_write_ex", "new_ssl", "free_ssl",
	} {
		p := spec.Programs[progName]
		if p == nil {
			t.Errorf("missing expected BPF program %q", progName)
			continue
		}
		if len(p.Instructions) == 0 {
			t.Errorf("BPF program %q has no instructions", progName)
		}
	}
}


