(() => {
  "use strict";

  const REPO = "zhengziyi0117/utap";
  const FALLBACK_VERSION = "v0.7.0";

  const I18N = {
    zh: {
      page_title: "uTap — Android Root eBPF 免证书 TLS 抓包器",
      skip: "跳到内容",
      nav_compare: "对比",
      nav_pipeline: "原理",
      nav_workflow: "双端",
      nav_limits: "边界",
      nav_download: "下载 APK",
      hero_badge: "Android Root eBPF 抓包器",
      hero_title: '免证书、不占 VPN<br><span class="nowrap">内核态 TLS 抓包</span>',
      hero_lead: "eBPF uprobe 旁路读取明文。不装系统 CA，不注入 Frida，手机直看或一键切电脑大屏。",
      hero_cta_download: "下载 ARM64 APK",
      hero_cta_github: "GitHub",
      wb_demo_note: "交互示意",
      tab_body: "正文",
      tab_headers: "请求头",
      tab_conn: "连接",
      tab_curl: "cURL",
      cmp_title: "换用旁路 eBPF 的理由",
      cmp_proxy: "代理 / VPN",
      cmp_frida_sub: "动态注入",
      cmp_utap_sub: "原生工作台",
      cmp_r1: "免系统 CA 证书",
      cmp_r1_p: "✕ 需信任 CA",
      cmp_r1_f: "△ 写绕过脚本",
      cmp_yes_cert: "✓ 免证书",
      cmp_r2: "不占 VPN 槽位",
      cmp_r2_p: "✕ 与代理冲突",
      cmp_yes_vpn: "✓ 共存",
      cmp_r3: "无注入 / 过 Pinning",
      cmp_r3_p: "✕ Pinning 断连",
      cmp_r3_f: "✕ 易触发风控",
      cmp_yes_ebpf: "✓ 内核旁路",
      cmp_r4: "移动端 UI + 大屏",
      cmp_r4_p: "✓ 界面成熟",
      cmp_r4_f: "✕ 命令行日志",
      cmp_r4_c: "✕ 手敲命令",
      cmp_r4_u: "✓ 选 App 即抓 + Web 大屏",
      pipe_title: "三段数据管线",
      p1_title: "原地挂载系统与 APK 内置库",
      p1_desc: "按 ZIP 与 ELF 偏移直接挂载 <code>libssl.so</code>，不修改或解包目标 APK。",
      p2_title: "按连接隔离 HTTP/2 与 HTTP/1.1",
      p2_desc: "独立维护双向 HPACK 动态表，按 <code>stream</code> 关联请求响应与真实耗时。",
      p3_title: "自动解压、结构预览与重发",
      p3_desc: "支持 Brotli、JSON 树、gRPC / Protobuf 预览及保留 301/302 的全屏 Replay。",
      wf_title: "手机单兵，随时切上电脑大屏",
      wf_mobile_title: "原生 Material 3 与多厂商灵动岛",
      wf_web_title: "Web Inspector 电脑大屏协同",
      tag_uid: "按 UID 精准过滤",
      tag_relaunch: "一键冷重启重建 HPACK",
      tag_replay: "全屏编辑重发",
      tag_monet: "Monet 动态取色",
      web_lan_label: "局域网直连",
      web_token_label: "6 位口令",
      web_usb_label: "USB 转发",
      btn_copy: "复制",
      btn_copied: "已复制",
      tag_3pane: "实时三栏查包",
      tag_har: "标准 HAR 1.2 导出",
      tag_local: "纯本地零上传",
      qs_title: "三步上手",
      qs_1: "从 Releases 安装 arm64 APK",
      qs_2: "授予 Root 与通知权限",
      qs_3: "选定目标 App，点按开始捕获",
      btn_readme: "本地构建文档",
      bnd_title: "已知边界",
      bnd_1: "暂不覆盖 QUIC / HTTP/3、静态剥离符号库（部分 Cronet / Flutter）与 Go TLS",
      bnd_2: "单次调用 192 KB · 单向正文 512 KB · 解压 1 MB · 内存 2,000 条（超限明确标注）",
      bnd_3: "暂不支持 WebSocket 帧解码，不修改系统 SELinux 与锁屏省电策略",
      link_validation: "查看真机验证记录 (VALIDATION.md)",
      footer_note: "开源本地调试工具（eCapture · cilium/ebpf · Brotli）"
    },
    en: {
      page_title: "uTap — Cert-free Root eBPF TLS Inspector for Android",
      skip: "Skip to content",
      nav_compare: "Compare",
      nav_pipeline: "Pipeline",
      nav_workflow: "Mobile & Web",
      nav_limits: "Limits",
      nav_download: "Download",
      hero_badge: "Android Root eBPF Inspector",
      hero_title: "Cert-free, VPN-free<br>kernel TLS capture",
      hero_lead: "Passive eBPF uprobe capture. No system CA, no Frida injection—inspect on-device or on desktop.",
      hero_cta_download: "Download ARM64 APK",
      hero_cta_github: "GitHub",
      wb_demo_note: "Interactive preview",
      tab_body: "Body",
      tab_headers: "Headers",
      tab_conn: "Conn",
      tab_curl: "cURL",
      cmp_title: "Why passive eBPF",
      cmp_proxy: "Proxy / VPN",
      cmp_frida_sub: "Injection",
      cmp_utap_sub: "Native app",
      cmp_r1: "No system CA cert",
      cmp_r1_p: "✕ CA required",
      cmp_r1_f: "△ Hook scripts",
      cmp_yes_cert: "✓ Cert-free",
      cmp_r2: "Keeps VPN slot free",
      cmp_r2_p: "✕ Conflicts",
      cmp_yes_vpn: "✓ Coexists",
      cmp_r3: "Zero injection / Pinning",
      cmp_r3_p: "✕ Pinning fails",
      cmp_r3_f: "✕ Anti-debug risk",
      cmp_yes_ebpf: "✓ Kernel probe",
      cmp_r4: "Mobile UI + Desktop",
      cmp_r4_p: "✓ Mature UI",
      cmp_r4_f: "✕ Terminal logs",
      cmp_r4_c: "✕ Manual CLI",
      cmp_r4_u: "✓ Native UI + Web Inspector",
      pipe_title: "Three-stage pipeline",
      p1_title: "In-place system & APK library mounts",
      p1_desc: "Attaches <code>libssl.so</code> via ZIP + ELF offsets without unpacking or modifying APKs.",
      p2_title: "Per-connection HTTP/2 & HTTP/1.1",
      p2_desc: "Isolated HPACK tables per direction with <code>stream</code> pairing and real latency.",
      p3_title: "Decode, inspect, and Replay",
      p3_desc: "Brotli, JSON tree, schema-less gRPC/Protobuf, and full-screen Replay keeping 301/302.",
      wf_title: "Agile on phone, wide on desktop",
      wf_mobile_title: "Material 3 & Live Island",
      wf_web_title: "Desktop Web Inspector",
      tag_uid: "UID app filter",
      tag_relaunch: "Cold relaunch for HPACK",
      tag_replay: "Full-screen Replay",
      tag_monet: "Monet dynamic color",
      web_lan_label: "LAN Wi-Fi",
      web_token_label: "6-digit token",
      web_usb_label: "USB forward",
      btn_copy: "Copy",
      btn_copied: "Copied",
      tag_3pane: "Live 3-pane UI",
      tag_har: "HAR 1.2 export",
      tag_local: "100% local",
      qs_title: "Three steps to start",
      qs_1: "Install the arm64 APK from Releases",
      qs_2: "Grant Root and notification access",
      qs_3: "Pick a target app and tap Start",
      btn_readme: "Build docs",
      bnd_title: "Known limits",
      bnd_1: "No QUIC / HTTP/3, stripped static TLS (some Cronet / Flutter), or Go TLS",
      bnd_2: "Caps: 192 KB/call · 512 KB body · 1 MB inflate · 2,000 items (explicitly flagged)",
      bnd_3: "No WebSocket frames; never alters SELinux or OEM battery sleep policies",
      link_validation: "Read device validation log (VALIDATION.md)",
      footer_note: "Open-source local inspector (eCapture · cilium/ebpf · Brotli)"
    }
  };

  const SAMPLES = [
    {
      id: "h2-brotli",
      method: "GET",
      status: 200,
      path: "/v2/feed/timeline",
      url: "https://api.example.net/v2/feed/timeline?cursor=94021",
      proto: "H2",
      badge: "Brotli · JSON",
      duration: "42 ms",
      probeLine: "UID 10311 · APK ELF +0x75341d8 · pid:18420 · ssl:0x7a4c",
      meta: "H2 · stream #17 · Brotli → 14.8 KB · 42 ms",
      headers: [
        [":method", "GET"],
        [":authority", "api.example.net"],
        [":path", "/v2/feed/timeline?cursor=94021"],
        [":status", "200"],
        ["content-encoding", "br"],
        ["content-type", "application/json; charset=utf-8"]
      ],
      connInfo: [
        ["App", "Example App · UID 10311"],
        ["Library", "split_config.arm64_v8a.apk!/lib/arm64-v8a/libssl.so"],
        ["Key", "pid=18420 · ssl=0x7a4c9120 · gen=2"],
        ["Stream", "HTTP/2 #17 · HPACK synced"]
      ],
      bar_zh: "Brotli 自动解压 · JSON 树",
      bar_en: "Brotli inflated · JSON tree",
      barBadge: "3.9 KB → 14.8 KB",
      body:
        '<pre class="code-view">{\n' +
        '  <span class="tok-key">"code"</span>: <span class="tok-num">0</span>,\n' +
        '  <span class="tok-key">"cursor"</span>: <span class="tok-str">"94021"</span>,\n' +
        '  <span class="tok-key">"items"</span>: [{\n' +
        '    <span class="tok-key">"id"</span>: <span class="tok-str">"evt_88412"</span>,\n' +
        '    <span class="tok-key">"protocol"</span>: <span class="tok-str">"h2"</span>,\n' +
        '    <span class="tok-key">"latency_ms"</span>: <span class="tok-num">42</span>\n' +
        '  }]\n' +
        '}</pre>',
      curl: "curl -X GET 'https://api.example.net/v2/feed/timeline?cursor=94021' \\\n  -H 'accept-encoding: br, gzip' --compressed"
    },
    {
      id: "grpc-proto",
      method: "POST",
      status: 200,
      path: "/v1.Search/DefaultWords",
      url: "https://grpc.example.net/app.interface.v1.Search/DefaultWords",
      proto: "H2",
      badge: "gRPC · Protobuf",
      duration: "68 ms",
      probeLine: "UID 10311 · APK ELF +0x7534504 · pid:18420 · ssl:0x7a4c",
      meta: "H2 · stream #23 · application/grpc · 68 ms",
      headers: [
        [":method", "POST"],
        [":authority", "grpc.example.net"],
        ["content-type", "application/grpc"],
        ["grpc-encoding", "gzip"],
        [":status", "200"],
        ["grpc-status", "0"]
      ],
      connInfo: [
        ["App", "Example App · UID 10311"],
        ["Library", "split_config.arm64_v8a.apk!/lib/arm64-v8a/libssl.so"],
        ["Key", "pid=18420 · ssl=0x7a4c9120 · gen=2"],
        ["Decoder", "Schema-less Protobuf wire inspector"]
      ],
      bar_zh: "gRPC 解压 · 无 Schema Protobuf",
      bar_en: "gRPC · schema-less Protobuf",
      barBadge: "grpc-status: 0",
      body:
        '<pre class="code-view"><span class="tok-cmt">// Frame #0 · gzip · 412 bytes</span>\n' +
        '<span class="tok-wire">#1</span> string  = <span class="tok-str">"eBPF uprobe inspector"</span>\n' +
        '<span class="tok-wire">#2</span> varint  = <span class="tok-num">1764512400</span>\n' +
        '<span class="tok-wire">#4</span> message = {\n' +
        '  <span class="tok-wire">#1</span> string = <span class="tok-str">"android-arm64"</span>\n' +
        '  <span class="tok-wire">#3</span> varint = <span class="tok-num">200</span>\n' +
        '}</pre>',
      curl: "curl -X POST 'https://grpc.example.net/app.interface.v1.Search/DefaultWords' \\\n  -H 'content-type: application/grpc' --data-binary '@req.grpc'"
    },
    {
      id: "h1-replay",
      method: "POST",
      status: 302,
      path: "/v1/events/redirect",
      url: "https://edge.example.org/v1/events/redirect",
      proto: "H1.1",
      badge: "Chunked · 302",
      duration: "115 ms",
      probeLine: "UID 10311 · Conscrypt libssl.so · pid:18420 · ssl:0x7b10",
      meta: "HTTP/1.1 · chunked · 302 preserved · 115 ms",
      headers: [
        ["Host", "edge.example.org"],
        ["Transfer-Encoding", "chunked"],
        ["HTTP/1.1", "302 Found"],
        ["Location", "https://edge.example.org/v2/events/ack"]
      ],
      connInfo: [
        ["App", "Example App · UID 10311"],
        ["Library", "/apex/com.android.conscrypt/lib64/libssl.so"],
        ["Key", "pid=18420 · ssl=0x7b104480 · gen=1"],
        ["Replay", "followRedirects=false (preserves 301/302)"]
      ],
      bar_zh: "Replay 保留 302 重定向原文",
      bar_en: "302 preserved verbatim in Replay",
      barBadge: "640 B",
      body:
        '<pre class="code-view"><span class="tok-cmt">HTTP/1.1 302 Found</span>\n' +
        '<span class="tok-key">Location</span>: <span class="tok-str">https://edge.example.org/v2/events/ack</span>\n\n' +
        'Redirecting to /v2/events/ack</pre>',
      curl: "curl -i -X POST 'https://edge.example.org/v1/events/redirect' \\\n  --data 'batch=1&source=mobile'"
    },
    {
      id: "h2-webp",
      method: "GET",
      status: 200,
      path: "/assets/banner.webp",
      url: "https://cdn.example.net/assets/banner.webp",
      proto: "H2",
      badge: "image/webp",
      duration: "31 ms",
      probeLine: "UID 10311 · Conscrypt libssl.so · pid:18420 · ssl:0x7c02",
      meta: "H2 · stream #9 · image/webp · 28.4 KB · 31 ms",
      headers: [
        [":method", "GET"],
        [":authority", "cdn.example.net"],
        [":status", "200"],
        ["content-type", "image/webp"],
        ["content-length", "29082"]
      ],
      connInfo: [
        ["App", "Example App · UID 10311"],
        ["Library", "/apex/com.android.conscrypt/lib64/libssl.so"],
        ["Key", "pid=18420 · ssl=0x7c028a00 · gen=4"],
        ["HAR 1.2", "Base64 response.content"]
      ],
      bar_zh: "原生图片预览",
      bar_en: "Native image preview",
      barBadge: "image/webp",
      body:
        '<div class="webp-preview">' +
        '  <div class="webp-thumb">WEBP</div>' +
        '  <div>' +
        '    <div style="font-weight:600;font-size:13px;">banner.webp</div>' +
        '    <div class="mono" style="font-size:11.5px;color:#4B566B;">1280×720 · 28.4 KB · HAR Base64</div>' +
        '  </div>' +
        '</div>',
      curl: "curl -X GET 'https://cdn.example.net/assets/banner.webp' -o banner.webp"
    }
  ];

  const ISLAND_VENDORS = {
    hyperos: { zh: "HyperOS 焦点通知 · 146 条 · 1.64 MB", en: "HyperOS Focus Island · 146 req · 1.64 MB" },
    coloros: { zh: "ColorOS 流体云 · 实时计数与快捷停止", en: "ColorOS Live Alerts · live count" },
    originos: { zh: "OriginOS 原子岛 · 后台抓包同步", en: "OriginOS Atomic Island · live sync" },
    flyme: { zh: "Flyme 实况通知 · 状态胶囊常驻", en: "Flyme Live Pill · active capture" },
    android: { zh: "Android Live Update · 快捷清空与停止", en: "Android Live Update · quick actions" }
  };

  let currentLang = "zh";
  let currentSampleId = SAMPLES[0].id;
  let currentTab = "body";
  let currentVendor = "hyperos";

  const $ = (sel) => document.querySelector(sel);
  const $$ = (sel) => Array.from(document.querySelectorAll(sel));

  function esc(str) {
    return String(str)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function renderSampleList() {
    const listEl = $("#wb-list");
    if (!listEl) return;

    listEl.innerHTML = SAMPLES.map((s) => {
      const selected = s.id === currentSampleId;
      const mc = s.method === "GET" ? "method-get" : "method-post";
      const sc = s.status >= 300 ? "status-warn" : "status-ok";
      return (
        `<button type="button" class="wb-item${selected ? " is-selected" : ""}" role="option" aria-selected="${selected}" data-sample="${s.id}">` +
        `<div class="wb-item-top"><span class="method-pill ${mc}">${s.method}</span><span class="status-pill ${sc}">${s.status}</span><span class="tag-pill">${s.proto}</span></div>` +
        `<div class="wb-item-path">${esc(s.path)}</div>` +
        `<div class="wb-item-meta"><span>${esc(s.badge)}</span><span>${esc(s.duration)}</span></div>` +
        `</button>`
      );
    }).join("");

    $$("#wb-list .wb-item").forEach((btn) => {
      btn.addEventListener("click", () => {
        currentSampleId = btn.dataset.sample;
        renderSampleList();
        renderInspector();
      });
    });
  }

  function renderInspector() {
    const s = SAMPLES.find((item) => item.id === currentSampleId) || SAMPLES[0];

    $("#wb-probe-line").textContent = s.probeLine;
    const mEl = $("#ins-method");
    mEl.textContent = s.method;
    mEl.className = "method-pill " + (s.method === "GET" ? "method-get" : "method-post");

    const sEl = $("#ins-status");
    sEl.textContent = String(s.status);
    sEl.className = "status-pill " + (s.status >= 300 ? "status-warn" : "status-ok");

    $("#ins-url").textContent = s.url;
    $("#ins-meta").textContent = s.meta;

    const pane = $("#wb-pane");
    if (currentTab === "body") {
      const label = currentLang === "zh" ? s.bar_zh : s.bar_en;
      pane.innerHTML = `<div class="pane-bar"><span>${esc(label)}</span><span class="mono">${esc(s.barBadge)}</span></div>` + s.body;
    } else if (currentTab === "headers") {
      pane.innerHTML = '<table class="kv-table"><tbody>' +
        s.headers.map(([k, v]) => `<tr><th>${esc(k)}</th><td>${esc(v)}</td></tr>`).join("") +
        "</tbody></table>";
    } else if (currentTab === "conn") {
      pane.innerHTML = '<table class="kv-table"><tbody>' +
        s.connInfo.map(([k, v]) => `<tr><th>${esc(k)}</th><td>${esc(v)}</td></tr>`).join("") +
        "</tbody></table>";
    } else {
      const btnText = I18N[currentLang].btn_copy;
      pane.innerHTML =
        `<div class="pane-bar"><span>cURL</span><button type="button" class="copy-btn copy-btn-light" id="pane-copy-curl">${btnText}</button></div>` +
        `<pre class="code-view">${esc(s.curl)}</pre>`;
      const b = $("#pane-copy-curl");
      if (b) b.addEventListener("click", () => copyText(s.curl, b));
    }
  }

  function renderIsland() {
    const v = ISLAND_VENDORS[currentVendor] || ISLAND_VENDORS.hyperos;
    const countEl = $("#island-count");
    const capEl = $("#island-caption");
    const pillEl = $("#island-pill");

    if (countEl) countEl.textContent = currentLang === "zh" ? "146条" : "146 req";
    if (capEl) capEl.textContent = currentLang === "zh" ? v.zh : v.en;
    if (pillEl) {
      pillEl.style.transform = "scale(0.97)";
      requestAnimationFrame(() => setTimeout(() => { pillEl.style.transform = "scale(1)"; }, 90));
    }
  }

  async function copyText(text, btn) {
    try {
      await navigator.clipboard.writeText(text);
    } catch (_) {
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.select();
      document.execCommand("copy");
      document.body.removeChild(ta);
    }
    btn.textContent = I18N[currentLang].btn_copied;
    btn.classList.add("is-copied");
    setTimeout(() => {
      btn.textContent = I18N[currentLang].btn_copy;
      btn.classList.remove("is-copied");
    }, 1500);
  }

  function applyLanguage(lang) {
    currentLang = lang;
    const dict = I18N[lang];
    document.documentElement.lang = lang === "zh" ? "zh-CN" : "en";
    document.title = dict.page_title;

    const toggle = $("#lang-toggle");
    if (toggle) toggle.textContent = lang === "zh" ? "EN" : "中文";

    $$("[data-i18n]").forEach((el) => {
      const key = el.dataset.i18n;
      if (!(key in dict)) return;
      const val = dict[key];
      if (val.includes("<")) {
        el.innerHTML = val;
      } else {
        const sub = el.querySelector(".th-sub");
        if (sub) {
          el.firstChild.nodeValue = val;
        } else {
          el.textContent = val;
        }
      }
    });

    renderInspector();
    renderIsland();
  }

  async function syncLatestRelease() {
    try {
      const res = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, {
        headers: { Accept: "application/vnd.github+json" }
      });
      if (!res.ok) return;
      const data = await res.json();
      const tag = data.tag_name || FALLBACK_VERSION;
      const releaseUrl = data.html_url || `https://github.com/${REPO}/releases/latest`;
      const apkAsset = Array.isArray(data.assets)
        ? data.assets.find((a) => /arm64-release\.apk$/i.test(a.name))
        : null;
      const downloadUrl = apkAsset ? apkAsset.browser_download_url : releaseUrl;

      ["#nav-version", "#hero-release-link"].forEach((id) => {
        const el = $(id);
        if (el) el.textContent = tag;
      });
      const hr = $("#hero-release-link");
      if (hr) hr.href = releaseUrl;
      ["#nav-download", "#hero-download", "#footer-download"].forEach((id) => {
        const el = $(id);
        if (el) el.href = downloadUrl;
      });
    } catch (_) {}
  }

  function init() {
    renderSampleList();
    renderInspector();
    renderIsland();

    $$(".wb-tab").forEach((tab) => {
      tab.addEventListener("click", () => {
        currentTab = tab.dataset.tab;
        $$(".wb-tab").forEach((t) => {
          const active = t === tab;
          t.classList.toggle("is-active", active);
          t.setAttribute("aria-selected", String(active));
        });
        renderInspector();
      });
    });

    $$(".island-controls .chip").forEach((chip) => {
      chip.addEventListener("click", () => {
        currentVendor = chip.dataset.vendor;
        $$(".island-controls .chip").forEach((c) => c.classList.toggle("is-active", c === chip));
        renderIsland();
      });
    });

    $$("[data-copy]").forEach((btn) => {
      btn.addEventListener("click", () => copyText(btn.dataset.copy, btn));
    });

    const langBtn = $("#lang-toggle");
    if (langBtn) langBtn.addEventListener("click", () => applyLanguage(currentLang === "zh" ? "en" : "zh"));

    syncLatestRelease();
  }

  init();
})();
