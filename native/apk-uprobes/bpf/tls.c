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
static void *(*lookup)(void *, const void *) = (void *)1;
static long (*update)(void *, const void *, const void *, u64) = (void *)2;
static long (*del)(void *, const void *) = (void *)3;
static u64 (*ktime)(void) = (void *)5;
static u64 (*pid_tid)(void) = (void *)14;
static u64 (*uid_gid)(void) = (void *)15;
static long (*comm)(void *, u32) = (void *)16;
static long (*output)(void *, void *, u64, void *, u64) = (void *)25;
static long (*read_user)(void *, u32, const void *) = (void *)112;
static __attribute__((always_inline)) int allowed(u64 id) {
    u32 zero = 0; struct config *c = lookup(&filter, &zero);
    return c && (!c->uid || c->uid == (u32)uid_gid()) && (!c->pid || c->pid == id >> 32);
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
    if (c.count) { u64 count = 0; if (n != 1 || read_user(&count, 8, (void *)c.count)) return 0; n = count; }
    if (n <= 0 || n > 0x7fffffff) return 0;
    u32 zero = 0; struct event *e = lookup(&scratch, &zero); if (!e) return 0;
    struct key key = {c.ssl, id >> 32, 0}; struct conn *conn = lookup(&connections, &key);
    if (!conn) { struct conn fresh = {ktime(), 0, 0, 0}; update(&connections, &key, &fresh, 1); conn = lookup(&connections, &key); if (!conn) return 0; }
    e->ssl = c.ssl; e->generation = conn->generation;
    e->pid = id >> 32; e->tid = id; e->uid = uid_gid(); e->direction = direction | (conn->started ? 2 : 0);
    comm(e->comm, 16);
    #pragma unroll
    for (int i = 0; i < 8; i++) {
        long remaining = n - i * 24576;
        if (remaining <= 0) break;
        u32 size = remaining > 24576 ? 24576 : remaining;
        size &= 32767;
        if (size > 24576) return 0;
        e->time = ktime();
        if (direction) e->seq = ++conn->read_seq; else e->seq = ++conn->write_seq;
        e->len = size; e->original = (i == 7) ? remaining : size;
        if (read_user(e->data, size, (void *)(c.buf + i * 24576))) return 0;
        output(ctx, &events, 0xffffffffULL, e, 72 + size);
    }
    return 0;
}
SEC("uprobe/read") int enter_read(struct regs *ctx) { return enter(ctx, &reads, 0); }
SEC("uretprobe/read") int leave_read(struct regs *ctx) { return leave(ctx, &reads, 1); }
SEC("uprobe/write") int enter_write(struct regs *ctx) { return enter(ctx, &writes, 0); }
SEC("uretprobe/write") int leave_write(struct regs *ctx) { return leave(ctx, &writes, 0); }
SEC("uprobe/read_ex") int enter_read_ex(struct regs *ctx) { return enter(ctx, &reads, 1); }
SEC("uprobe/write_ex") int enter_write_ex(struct regs *ctx) { return enter(ctx, &writes, 1); }
SEC("uretprobe/new") int new_ssl(struct regs *ctx) { u64 id = pid_tid(); if (!allowed(id) || !ctx->x[0]) return 0; struct key key = {ctx->x[0], id >> 32, 0}; struct conn fresh = {ktime(), 0, 0, 1}; update(&connections, &key, &fresh, 0); return 0; }
SEC("uprobe/free") int free_ssl(struct regs *ctx) { u64 id = pid_tid(); if (!allowed(id)) return 0; struct key key = {ctx->x[0], id >> 32, 0}; del(&connections, &key); return 0; }
char _license[] SEC("license") = "GPL";
