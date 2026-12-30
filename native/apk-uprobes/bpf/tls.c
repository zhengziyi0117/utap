// arm64 SSL API probes. Public SSL* arguments avoid private BoringSSL layouts.
typedef unsigned long long u64;
typedef unsigned int u32;
#define SEC(name) __attribute__((section(name), used))
#define __uint(name, val) int (*name)[val]
#define __type(name, val) val *name
struct regs { u64 x[31]; u64 sp, pc, pstate; };
struct call { u64 ssl, buf, count; };
struct key { u64 ssl; u32 pid, pad; };
struct conn { u64 generation, read_seq, write_seq, started; };
struct config { u32 uid, pid; };
struct event { u64 time, ssl, generation, seq; u32 pid, tid, uid, direction, len, original; char comm[16]; unsigned char data[24576]; };
struct { __uint(type, 1); __uint(max_entries, 4096); __type(key, u64); __type(value, struct call); } reads SEC(".maps"), writes SEC(".maps");
struct { __uint(type, 9); __uint(max_entries, 8192); __type(key, struct key); __type(value, struct conn); } connections SEC(".maps");
struct { __uint(type, 2); __uint(max_entries, 1); __type(key, u32); __type(value, struct config); } filter SEC(".maps");
struct { __uint(type, 6); __uint(max_entries, 1); __type(key, u32); __type(value, struct event); } scratch SEC(".maps");
struct { __uint(type, 4); __type(key, u32); __type(value, u32); } events SEC(".maps");
_Static_assert(__builtin_offsetof(struct event, data) == 72, "perf header layout");
static void *(*lookup)(void *, const void *) = (void *)1;
static long (*update)(void *, const void *, const void *, u64) = (void *)2;
static long (*del)(void *, const void *) = (void *)3;
static u64 (*ktime)(void) = (void *)5;
static u64 (*pid_tid)(void) = (void *)14;
static u64 (*uid_gid)(void) = (void *)15;
static long (*comm)(void *, u32) = (void *)16;
static long (*output)(void *, void *, u64, void *, u64) = (void *)25;
static long (*read_user)(void *, u32, const void *) = (void *)112;
static long (*read_user_str)(void *, u32, const void *) = (void *)114;
static __attribute__((always_inline)) int allowed(u64 id) {
    u32 zero = 0; struct config *c = lookup(&filter, &zero);
    return c && (!c->uid || c->uid == (u32)uid_gid()) && (!c->pid || c->pid == id >> 32);
}
static __attribute__((always_inline)) struct conn *connection(u64 ssl, u64 id) {
    struct key key = {ssl, id >> 32, 0};
    struct conn *conn = lookup(&connections, &key);
    if (!conn) {
        struct conn fresh = {ktime(), 0, 0, 0};
        update(&connections, &key, &fresh, 1);
        conn = lookup(&connections, &key);
    }
    return conn;
}
static __attribute__((always_inline)) long read_user_flex(void *dst, u32 size, u64 *addr_io) {
    u64 addr = *addr_io;
    long err = read_user(dst, size, (void *)addr);
    if (err && (addr >> 56)) {
        u64 untagged = addr & 0x00ffffffffffffffULL;
        err = read_user(dst, size, (void *)untagged);
        if (!err) *addr_io = untagged;
    }
    if (err && ((addr >> 48) & 0xff)) {
        u64 stripped = addr & 0x0000ffffffffffffULL;
        err = read_user(dst, size, (void *)stripped);
        if (!err) *addr_io = stripped;
    }
    return err;
}
static __attribute__((always_inline)) long read_user_str_flex(void *dst, u32 size, u64 addr) {
    long n = read_user_str(dst, size, (void *)addr);
    if (n < 0 && (addr >> 56)) {
        n = read_user_str(dst, size, (void *)(addr & 0x00ffffffffffffffULL));
    }
    if (n < 0 && ((addr >> 48) & 0xff)) {
        n = read_user_str(dst, size, (void *)(addr & 0x0000ffffffffffffULL));
    }
    return n;
}
static __attribute__((always_inline)) int sni_event(struct regs *ctx, u64 name) {
    u64 id = pid_tid(), ssl = ctx->x[0];
    if (!allowed(id) || !ssl || !name) return 0;
    u32 zero = 0;
    struct event *e = lookup(&scratch, &zero);
    if (!e) return 0;
    struct conn *conn = connection(ssl, id);
    if (!conn) return 0;
    long n = read_user_str_flex(e->data, 256, name);
    if (n <= 1 || n >= 256) return 0; // Never publish a truncated hostname.
    u32 size = (n - 1) & 255;
    e->time = ktime(); e->ssl = ssl; e->generation = conn->generation; e->seq = 0;
    e->pid = id >> 32; e->tid = id; e->uid = uid_gid(); e->direction = 4;
    e->len = size; e->original = size; comm(e->comm, 16);
    output(ctx, &events, 0xffffffffULL, e, 72 + size);
    return 0;
}
static __attribute__((always_inline)) int fd_event(struct regs *ctx, int fd) {
    u64 id = pid_tid(), ssl = ctx->x[0];
    if (!allowed(id) || !ssl || fd < 0) return 0;
    u32 zero = 0;
    struct event *e = lookup(&scratch, &zero);
    if (!e) return 0;
    struct conn *conn = connection(ssl, id);
    if (!conn) return 0;
    e->time = ktime(); e->ssl = ssl; e->generation = conn->generation; e->seq = 0;
    e->pid = id >> 32; e->tid = id; e->uid = uid_gid(); e->direction = 8;
    e->len = 0; e->original = (u32)fd; comm(e->comm, 16);
    output(ctx, &events, 0xffffffffULL, e, 72);
    return 0;
}
static __attribute__((always_inline)) int enter(struct regs *ctx, void *calls, int ex) {
    u64 id = pid_tid(); if (!allowed(id)) return 0;
    struct call c = {ctx->x[0], ctx->x[1], ex ? ctx->x[3] : 0};
    update(calls, &id, &c, 0); return 0;
}
static __attribute__((always_inline)) int leave(struct regs *ctx, void *calls, u32 direction) {
    u64 id = pid_tid(); struct call *ptr = lookup(calls, &id); if (!ptr) return 0;
    struct call c = *ptr; del(calls, &id);
    long n = (int)ctx->x[0];
    if (c.count) {
        u64 count = 0;
        u64 count_addr = c.count;
        if (n != 1 || read_user_flex(&count, 8, &count_addr)) return 0;
        n = count;
    }
    if (n <= 0 || n > 0x7fffffff) return 0;
    u32 zero = 0; struct event *e = lookup(&scratch, &zero); if (!e) return 0;
    struct conn *conn = connection(c.ssl, id); if (!conn) return 0;
    e->ssl = c.ssl; e->generation = conn->generation;
    e->pid = id >> 32; e->tid = id; e->uid = uid_gid(); e->direction = direction | (conn->started ? 2 : 0);
    comm(e->comm, 16);
    u64 buf = c.buf;
    #pragma unroll
    for (int i = 0; i < 8; i++) {
        long remaining = n - i * 24576;
        if (remaining <= 0) break;
        u32 size = remaining > 24576 ? 24576 : remaining;
        size &= 32767;
        if (size > 24576) return 0;
        e->time = ktime();
        // Report omitted plaintext explicitly. A failed copy emits one sequenced
        // empty record with the real omitted byte count, never stale scratch bytes.
        long failed;
        if (i == 0) {
            failed = read_user_flex(e->data, size, &buf);
        } else {
            failed = read_user(e->data, size, (void *)(buf + i * 24576));
        }
        if (direction) e->seq = ++conn->read_seq; else e->seq = ++conn->write_seq;
        e->len = size; e->original = (i == 7) ? remaining : size;
        if (failed) {
            e->len = 0; e->original = remaining;
            output(ctx, &events, 0xffffffffULL, e, 72);
            // Emit a compact non-payload diagnostic record with raw errno, failing pointer, and size.
            e->direction = direction | 16;
            e->generation = buf + (u64)i * 24576;
            e->seq = (u64)failed;
            e->len = 0;
            e->original = size;
            output(ctx, &events, 0xffffffffULL, e, 72);
            return 0;
        }
        output(ctx, &events, 0xffffffffULL, e, 72 + size);
    }
    return 0;
}
SEC("uprobe/sni") int enter_sni(struct regs *ctx) { return sni_event(ctx, ctx->x[1]); }
SEC("uprobe/ctrl") int enter_ctrl(struct regs *ctx) {
    if ((u32)ctx->x[1] != 55 || ctx->x[2] != 0) return 0;
    return sni_event(ctx, ctx->x[3]);
}
SEC("uprobe/fd") int enter_fd(struct regs *ctx) { return fd_event(ctx, (int)ctx->x[1]); }
SEC("uprobe/read") int enter_read(struct regs *ctx) { return enter(ctx, &reads, 0); }
SEC("uretprobe/read") int leave_read(struct regs *ctx) { return leave(ctx, &reads, 1); }
SEC("uprobe/write") int enter_write(struct regs *ctx) { return enter(ctx, &writes, 0); }
SEC("uretprobe/write") int leave_write(struct regs *ctx) { return leave(ctx, &writes, 0); }
SEC("uprobe/read_ex") int enter_read_ex(struct regs *ctx) { return enter(ctx, &reads, 1); }
SEC("uprobe/write_ex") int enter_write_ex(struct regs *ctx) { return enter(ctx, &writes, 1); }
SEC("uretprobe/new") int new_ssl(struct regs *ctx) { u64 id = pid_tid(); if (!allowed(id) || !ctx->x[0]) return 0; struct key key = {ctx->x[0], id >> 32, 0}; struct conn fresh = {ktime(), 0, 0, 1}; update(&connections, &key, &fresh, 0); return 0; }
SEC("uprobe/free") int free_ssl(struct regs *ctx) { u64 id = pid_tid(); if (!allowed(id)) return 0; struct key key = {ctx->x[0], id >> 32, 0}; del(&connections, &key); return 0; }
char _license[] SEC("license") = "GPL";
