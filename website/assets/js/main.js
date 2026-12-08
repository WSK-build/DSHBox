/* ============================================================
   DSHBox website — main.js
   Native JS only. Handles:
   1. EN/中文 language toggle (CSS-driven via <html lang>)
   2. Latest-release resolution via GitHub Releases API
      (30-minute localStorage cache, fallback to Releases page)
   3. "Copy download link" buttons
   4. Mobile navigation toggle + header scroll state
   5. Scroll-reveal animations (respects prefers-reduced-motion)
   ============================================================ */

(function () {
  "use strict";

  var REPOSITORY = "WSK-build/DSHBox";
  var RELEASE_API = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
  var RELEASE_FALLBACK = "https://github.com/" + REPOSITORY + "/releases/latest";
  var CACHE_KEY = "dshbox-latest-release";
  var CACHE_DURATION = 30 * 60 * 1000;
  var REQUEST_TIMEOUT = 10 * 1000;
  var LANG_KEY = "dshbox-lang";

  /* ---------------------------------------------------------
     i18n strings for JS-rendered dynamic texts
     --------------------------------------------------------- */

  var STR = {
    en: {
      latestOnGitHub: "Latest release on GitHub",
      copy: "Copy download link",
      copied: "Copied \u2713",
      copyFailed: "Copy failed"
    },
    zh: {
      latestOnGitHub: "最新版本见 GitHub",
      copy: "复制下载链接",
      copied: "已复制 \u2713",
      copyFailed: "复制失败"
    }
  };

  function t() {
    return document.documentElement.lang === "zh" ? STR.zh : STR.en;
  }

  /* 双版本下载入口：system = 系统 WebView 版，gecko = 内置 Gecko 版。
     两组按钮各自独立取址，任一方资源缺失时只回落该方，不影响另一方。 */
  var FLAVORS = ["system", "gecko"];
  var downloadButtons = {
    system: Array.prototype.slice.call(
      document.querySelectorAll("[id^='download-apk-system']")
    ),
    gecko: Array.prototype.slice.call(
      document.querySelectorAll("[id^='download-apk-gecko']")
    )
  };
  var releaseInfos = Array.prototype.slice.call(
    document.querySelectorAll("[id^='release-information']")
  );
  var copyButtons = Array.prototype.slice.call(
    document.querySelectorAll("[id^='copy-download-link']")
  );

  /* releaseState: null = still checking, {tag} = resolved,
     "fallback" = API unavailable */
  var releaseState = null;
  /* 每个版本的下载地址；资源缺失或 API 失败时回落到 Releases 页面。 */
  var currentApkUrls = { system: RELEASE_FALLBACK, gecko: RELEASE_FALLBACK };

  /* ---------------------------------------------------------
     1. Language toggle
     --------------------------------------------------------- */

  function setLang(lang, persist) {
    document.documentElement.lang = lang === "zh" ? "zh" : "en";
    if (persist) {
      try { localStorage.setItem(LANG_KEY, document.documentElement.lang); } catch (e) { /* optional */ }
    }
    var pressed = document.querySelectorAll(".lang-btn");
    Array.prototype.forEach.call(pressed, function (btn) {
      btn.setAttribute("aria-pressed", btn.getAttribute("data-lang-btn") === document.documentElement.lang ? "true" : "false");
    });
    /* 日期按 locale 重渲染（Release 说明正文来自 GitHub，保持维护者原语言，不翻译） */
    if (lastRelease) applyReleaseNotes(lastRelease);
    renderDynamic();
  }

  document.querySelectorAll(".lang-btn").forEach(function (btn) {
    btn.addEventListener("click", function () {
      setLang(btn.getAttribute("data-lang-btn"), true);
    });
  });

  setLang(document.documentElement.lang === "zh" ? "zh" : "en", false);

  /* ---------------------------------------------------------
     2. Latest release
     --------------------------------------------------------- */

  function formatBytes(bytes) {
    if (!Number.isFinite(bytes) || bytes <= 0) return "";
    var megabytes = bytes / 1024 / 1024;
    return megabytes.toFixed(1) + " MB";
  }

  /**
   * 按 flavor 选择 release 里的 APK 资源。
   *
   * 发布产物命名形如 `dshbox-v<version>-system-release.apk` /
   * `dshbox-v<version>-gecko-release.apk`：两者都是 ARM64 产物，
   * 因此只能靠 flavor 段区分，不能取"第一个 arm64 的 APK"。
   *
   * @param {Array} assets release 资源列表
   * @param {"system"|"gecko"} flavor 目标版本
   * @returns {Object|null} 命中的资源；缺失时返回 null，由调用方回落 Releases 页
   */
  function selectApk(assets, flavor) {
    var isGecko = flavor === "gecko";
    var candidates = (assets || []).filter(function (asset) {
      var name = String(asset.name || "");
      if (!name.toLowerCase().endsWith(".apk")) return false;
      return isGecko ? /gecko/i.test(name) : /system/i.test(name) && !/gecko/i.test(name);
    });
    if (!candidates.length) return null;
    /* 同名多产物时优先 release 包，避免误选 debug */
    var released = candidates.filter(function (asset) {
      return /release/i.test(asset.name);
    });
    return released[0] || candidates[0];
  }

  function applyRelease(release) {
    var systemApk = selectApk(release.assets, "system");
    var geckoApk = selectApk(release.assets, "gecko");
    if (!systemApk && !geckoApk) {
      throw new Error("No APK asset was found in the latest release.");
    }
    currentApkUrls = {
      system: systemApk ? systemApk.browser_download_url : RELEASE_FALLBACK,
      gecko: geckoApk ? geckoApk.browser_download_url : RELEASE_FALLBACK
    };
    releaseState = { tag: release.tag_name };
    // 下载指向实际已发布版本；较旧 Release 不覆盖新版页面的内容与构建数据。
    var currentPageVersion = pageVersion();
    var matchesPage = !currentPageVersion || compareVersions(release.tag_name, currentPageVersion) >= 0;
    lastRelease = matchesPage ? release : null;
    if (matchesPage) {
      applyReleaseNotes(release);
      applyFacts(release);
    }
    renderDynamic();
  }

  function applyFallback() {
    currentApkUrls = { system: RELEASE_FALLBACK, gecko: RELEASE_FALLBACK };
    releaseState = "fallback";
    /* 保留 HTML 里的静态兜底文案，不覆盖 */
    renderDynamic();
  }

  /* ---------------------------------------------------------
     2b. 「最新版本变化」板块（从 Release 说明自动生成）
     ---------------------------------------------------------
     数据源 = 同一个 GitHub Releases API 的 `body` 字段（Markdown）。
     因此**无需手工维护**：发布新 Release 时把要点写进 Release 说明，
     网站会自动更新（30 分钟缓存，见 CACHE_DURATION）。

     解析策略 —— 按实测到的真实写法分两趟：

       第一趟：**加粗标题 + 冒号说明** 的段落行
               （如 `**多语言适配**：界面暂且支持六种语言…`）
               ← 这是本项目 Release 说明的实际主结构，优先采用
       第二趟：Markdown 要点行（`- ` / `* ` / `+ `）
               ← 仅在上一趟没找到任何条目时启用（兼容另一种写法）

     排除项：标题行（`#`）、表格行（`|`）、纯链接、图片、
             git 自动生成的 "Full Changelog" 行。
     解析不出任何条目时**隐藏板块**（不显示空框），保留 HTML 静态兜底。 */

  var NOTES_FILES = Array.prototype.slice.call(
    /* 注意用 aside[id^='whats-new'] 而非裸的 [id^='whats-new']：
       板块内的标题元素 id 是 whats-new-*-title，也会被前缀选择器命中，
       导致标题被当成板块误加 data-state="empty"（实测踩到）。 */
    document.querySelectorAll("aside[id^='whats-new']")
  );
  var lastRelease = null;   /* 最近一次成功获取的 release（供语言切换时重渲染日期） */
  var MAX_NOTES = 5;       /* 解析上限：下载区展示满这个数 */
  var MAX_LEN = 160;       /* 单条正文解析上限（超出截断加省略号） */

  /* 各板块的展示深度。
     hero 是首屏里的精简卡，条目多了会把首页撑到两屏以上（手机 390×844 实测：
     5 条满长时 hero 高 1958px ≈ 2.3 屏），所以只留 2 条、单条也收紧到 80 字；
     下载区是「先看变化再下载」的完整语境，给满 5 条。
     两处共用同一份解析结果，只是截取深度不同。 */
  function sectionLimits(section) {
    return section.classList.contains("whats-new--hero")
      ? { notes: 2, len: 80 }
      : { notes: MAX_NOTES, len: MAX_LEN };
  }

  /** 按板块长度上限重整单条（解析期已截过一次，这里可能截得更短）。 */
  function reshapeNote(note, limit) {
    if (!note.body || note.body.length <= limit) return note;
    /* 去掉解析期已加的省略号，否则二次截断会留下「……」 */
    var base = note.body.replace(/\u2026$/, "");
    return { title: note.title, body: truncate(base, limit) };
  }

  /** 去掉行内 Markdown 记号，保留可读文本。 */
  function stripMarkdown(text) {
    return String(text)
      .replace(/!\[[^\]]*\]\([^)]*\)/g, "")        /* 图片 */
      .replace(/\[([^\]]+)\]\([^)]*\)/g, "$1")     /* 链接 → 文字 */
      .replace(/`([^`]+)`/g, "$1")                 /* 行内代码 */
      .replace(/\*\*([^*]+)\*\*/g, "$1")           /* 加粗 */
      .replace(/(^|\s)\*([^*]+)\*/g, "$1$2")       /* 斜体 */
      .replace(/~~([^~]+)~~/g, "$1")               /* 删除线 */
      .replace(/^\s*#+\s*/, "")                    /* 行首标题记号 */
      .replace(/\s+/g, " ")
      .trim();
  }

  function truncate(text, limit) {
    if (text.length <= limit) return text;
    return text.slice(0, limit - 1).replace(/[\s,;:，；：、-]+$/, "") + "\u2026";
  }

  /** 该行内容是否值得作为一条要点（排除元信息/自动 changelog/纯链接）。 */
  function isUsefulNote(text) {
    if (!text || text.length < 4) return false;
    if (/^(full changelog|changelog|compare)\b/i.test(text)) return false;
    if (/^https?:\/\//i.test(text)) return false;
    return true;
  }

  /** 该行是否应整体跳过（标题/表格/分隔线/引用等结构行）。 */
  function isStructuralLine(line) {
    var s = line.trim();
    if (!s) return true;
    if (s.charAt(0) === "|") return true;                    /* 表格 */
    if (/^#{1,6}\s/.test(s)) return true;                    /* 标题 */
    if (/^(-{3,}|\*{3,}|_{3,})$/.test(s)) return true;       /* 分隔线 */
    if (/^>\s?/.test(s)) return true;                        /* 引用 */
    if (/^```/.test(s)) return true;                         /* 代码围栏 */
    return false;
  }

  /**
   * 从 Release 说明里抽取要点（按正文出现顺序；**不截断**，截取深度由各板块自定）。
   *
   * 结构判定：优先用「- 要点」列表，只有整篇没有任何要点时才退回「**标题**：说明」。
   * 不能反过来「有标题行就用标题行」——双语发布说明里常见一行
   * `**Highlights**: …` 的概括句，它会命中标题形态，从而把下面真正的要点全部丢弃。
   *
   * @returns {Array<{title: string, body: string}>}
   */
  function parseReleaseNotes(body) {
    if (!body) return [];
    /* 兼容 CRLF 与偶发裸 CR（GitHub 返回的 body 实测为 CRLF） */
    var lines = String(body).split(/\r\n|\r|\n/);
    var bold = [];
    var bullets = [];

    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      if (isStructuralLine(line)) continue;

      /* 第一趟素材：**标题**：说明 */
      var mBold = line.match(/^\s*\*\*([^*]+)\*\*\s*[：:]\s*(.+)$/);
      if (mBold) {
        var bTitle = stripMarkdown(mBold[1]);
        var bBody = stripMarkdown(mBold[2]);
        if (bTitle && isUsefulNote(bBody)) {
          bold.push({ title: bTitle, body: truncate(bBody, MAX_LEN) });
          continue;
        }
      }

      /* 第二趟素材：- 要点（含首段加粗标题的形态） */
      var mBullet = line.match(/^\s*[-*+]\s+(.+)$/);
      if (mBullet) {
        var content = mBullet[1];
        var inner = content.match(/\*\*([^*]+)\*\*/);
        var title = inner ? stripMarkdown(inner[1]) : "";
        var plain = stripMarkdown(content);
        if (!isUsefulNote(plain)) continue;
        var rest = plain;
        if (title && plain.indexOf(title) === 0) {
          rest = plain.slice(title.length).replace(/^[\s:：—\-·]+/, "");
        }
        bullets.push({
          title: title,
          body: truncate(rest || plain, MAX_LEN)
        });
      }
    }

    return bullets.length ? bullets : bold;
  }

  /** 文本是否含中日韩统一表意文字（用于区分双语发布说明里的两种语种段落）。 */
  function isChineseText(text) {
    return /[\u4e00-\u9fff]/.test(String(text || ""));
  }

  /**
   * 按当前界面语言筛选要点。
   *
   * 发布说明是双语的（中文段 + 英文段各一份要点），不过滤会导致中文界面看到
   * 英文条目、英文界面看到中文条目。单语说明过滤后为空时退回全部，避免板块空白。
   */
  function pickNotesForLang(notes, lang) {
    if (!notes.length) return notes;
    var zh = lang === "zh";
    var wanted = notes.filter(function (note) {
      return isChineseText((note.title || "") + " " + (note.body || "")) === zh;
    });
    return wanted.length ? wanted : notes;
  }

  /** 渲染一条要点（标题 + 正文；无标题时只渲染正文）。 */
  function buildNoteItem(note) {
    var li = document.createElement("li");
    if (note.title) {
      var strong = document.createElement("strong");
      strong.textContent = note.title;
      li.appendChild(strong);
      if (note.body) li.appendChild(document.createTextNode(" — " + note.body));
    } else {
      li.textContent = note.body;
    }
    return li;
  }

  function applyReleaseNotes(release) {
    /* 双语说明按当前界面语言筛选一次，两处板块共用同一份结果。 */
    var notes = pickNotesForLang(
      parseReleaseNotes(release && release.body),
      document.documentElement.lang === "zh" ? "zh" : "en"
    );
    var tag = (release && release.tag_name) || "";
    var dateText = "";
    if (release && release.published_at) {
      var d = new Date(release.published_at);
      if (!isNaN(d.getTime())) {
        var lang = document.documentElement.lang === "zh" ? "zh-CN" : "en-US";
        dateText = d.toLocaleDateString(lang, { year: "numeric", month: "long", day: "numeric" });
      }
    }

    NOTES_FILES.forEach(function (section) {
      var list = section.querySelector("[data-release-list]");
      var badge = section.querySelector("[data-release-tag]");
      var dateEl = section.querySelector("[data-release-date]");
      var link = section.querySelector("[data-release-link]");

      if (badge && tag) badge.textContent = tag;
      if (dateEl && dateText) {
        dateEl.textContent = dateText;
        dateEl.hidden = false;
      }
      if (link) {
        link.href = release && release.html_url
          ? release.html_url
          : RELEASE_FALLBACK;
      }

      /* 无可用要点时继续显示页面内的双语静态说明。 */
      if (!notes.length || !list) {
        section.removeAttribute("data-state");
        return;
      }
      var limits = sectionLimits(section);
      list.textContent = "";
      notes.slice(0, limits.notes).forEach(function (note) {
        list.appendChild(buildNoteItem(reshapeNote(note, limits.len)));
      });
      section.removeAttribute("data-state");
    });
  }

  /* ---------------------------------------------------------
     2c. 统计栏「构建事实」—— 能自动取的自动取，取不到就保留 HTML 静态值
     ---------------------------------------------------------
     与上面两节共用同一次 Release 请求、同一份 30 分钟缓存，
     因此**不额外打 API、也不需要第二个数据文件**。

     来源分两类：

     ① Release 资源（每次发版自动变，零维护）
        · version      ← tag_name（本身带 v 前缀，与静态兜底同形）
        · apkSizeSystem ← `-system-release.apk` 资源的体积
        · apkSizeGecko  ← `-gecko-release.apk` 资源的体积
        · runtimeSize  ← 名字含 runtime 的 `.zip` 资源体积（运行环境包）
        · dshVersion   ← DSH 层资源名去掉 `.tar.zst`
                         该资源按 DSH 版本命名（如 `0.1.5-rc.2.tar.zst`），
                         版本号因此直接从文件名得来，不必另立一处事实源。

     ② Release 说明里的一行注释标记（**可选**）
        · testCount / moduleCount 没有公开的机器可读来源
          （公开仓库是发版投影，不含测试结果；测试数只在本地跑得出来）。
          约定在发布说明里写一行 `facts: tests=1203, modules=11`，
          外面套 HTML 注释记号即可 —— Releases 页面上读者看不到它。
          没有这一行 → 这两个数字保留 HTML 静态值，**不猜**。

     覆盖规则：只改写本次真的取到的键；取不到的保持原样
     （与下载按钮失败时保留静态兜底同一策略）。
     只写带 `data-fact` 的元素，不触碰第 2 / 2b 节已有的渲染目标。 */

  var FACT_SELECTOR = "[data-fact]";

  /**
   * 运行环境整包：名字含 runtime 的归档。
   *
   * 历史产物用 `.zip`，现行产物是 `.tar.zst`（如
   * `dshapp-runtime-debian-arm64-0.1.0.tar.zst`）——只认 `.zip` 会永远取不到体积。
   */
  function selectRuntimeBundle(assets) {
    return (
      (assets || []).find(function (asset) {
        return /runtime/i.test(asset.name) && /\.(zip|tar\.zst|tar\.gz|tgz)$/i.test(asset.name);
      }) || null
    );
  }

  /**
   * DSH 层：按 DSH 版本命名的 `.tar.zst`（如 `0.2.2-rc.5.tar.zst`）。
   *
   * 必须排除运行环境整包——它的名字也以 `.tar.zst` 结尾，靠资产顺序“碰巧”
   * 排除会在顺序变化时把 `dshapp-runtime-debian-arm64-0.1.0` 当成 DSH 版本显示。
   */
  function selectDshLayer(assets) {
    return (
      (assets || []).find(function (asset) {
        return /\.tar\.zst$/i.test(asset.name) && !/runtime/i.test(asset.name);
      }) || null
    );
  }

  /** `0.1.5-rc.2.tar.zst` → `0.1.5-rc.2`；取得不到则 null。 */
  function dshVersionOf(asset) {
    if (!asset) return null;
    var m = /^(.+)\.tar\.zst$/i.exec(asset.name);
    return m ? m[1] : null;
  }

  /**
   * 发布说明里的事实标记（可缺），形如 `facts: tests=1203, modules=11`（套 HTML 注释记号）。
   * @returns {Object} 键值对；没有标记时为空对象。
   */
  function parseFactMarker(body) {
    var m = /<!--\s*facts\s*:\s*([\s\S]*?)-->/i.exec(String(body || ""));
    if (!m) return {};
    var out = {};
    m[1].split(/[,;\n]/).forEach(function (pair) {
      var eq = pair.indexOf("=");
      if (eq < 1) return;
      var key = pair.slice(0, eq).trim();
      var value = pair.slice(eq + 1).trim();
      if (key && value) out[key] = value;
    });
    return out;
  }

  /** 本次真正可用的事实；取不到的键**不出现在结果里**，渲染时据此跳过。 */
  function collectFacts(release) {
    var facts = {};
    var assets = (release && release.assets) || [];

    if (release && release.tag_name) facts.version = release.tag_name;

    var systemApk = selectApk(assets, "system");
    if (systemApk && formatBytes(systemApk.size)) {
      facts.apkSizeSystem = formatBytes(systemApk.size);
    }

    var geckoApk = selectApk(assets, "gecko");
    if (geckoApk && formatBytes(geckoApk.size)) {
      facts.apkSizeGecko = formatBytes(geckoApk.size);
    }

    var bundle = selectRuntimeBundle(assets);
    if (bundle && formatBytes(bundle.size)) facts.runtimeSize = formatBytes(bundle.size);

    var dsh = dshVersionOf(selectDshLayer(assets));
    if (dsh) facts.dshVersion = dsh;

    var marker = parseFactMarker(release && release.body);
    if (marker.tests) facts.testCount = marker.tests;
    if (marker.modules) facts.moduleCount = marker.modules;

    return facts;
  }

  function applyFacts(release) {
    var facts = collectFacts(release);
    var nodes = document.querySelectorAll(FACT_SELECTOR);
    Array.prototype.forEach.call(nodes, function (el) {
      var value = facts[el.getAttribute("data-fact")];
      if (value === undefined) return;   /* 取不到 → 保留静态兜底，不清空 */
      el.textContent = value;
    });
  }

  function renderDynamic() {
    var s = t();

    FLAVORS.forEach(function (flavor) {
      var group = downloadButtons[flavor] || [];
      group.forEach(function (button) {
        if (releaseState && releaseState !== "fallback") {
          button.href = currentApkUrls[flavor] || RELEASE_FALLBACK;
          button.setAttribute("data-release-flavor", flavor);
        } else if (releaseState === "fallback") {
          button.href = RELEASE_FALLBACK;
          button.removeAttribute("data-release-flavor");
        }
        /* 文案由 HTML 的中英双语节点保持，JS 只切换目标地址，
           避免覆盖 lang-en / lang-zh 结构。 */
      });
    });

    releaseInfos.forEach(function (el) {
      if (releaseState && releaseState !== "fallback") {
        el.textContent = [releaseState.tag, "Android ARM64"]
          .filter(Boolean)
          .join(" \u00B7 ");
      } else if (releaseState === "fallback") {
        el.textContent = s.latestOnGitHub;
      }
    });

    copyButtons.forEach(function (button) {
      if (button.getAttribute("data-busy") !== "true") {
        button.textContent = s.copy;
      }
    });

    refreshDotLabels();
  }

  /**
   * 页面自带的版本号 —— 取 HTML 里 JSON-LD 的 softwareVersion（构建时写入，JS 从不修改）。
   *
   * 用途：识别「**新 HTML + 旧缓存**」。localStorage 里的 release 有 30 分钟有效期，
   * 而站点 HTML 每次发版都更新；若用户在发版后立刻访问，缓存里还留着上一版的
   * release 数据，而 loadLatestRelease() 是**缓存优先**的 —— 于是
   * 页面明明已经是新版本（下载按钮已指向新 APK），
   * 「最新版本变化」板块却还显示上一版的内容，看起来像"官网没更新"。
   * 实测踩到：v1.3.1 发布后官网仍显示 v1.3.0 的更新要点。
   */
  function pageVersion() {
    try {
      var ld = document.querySelector('script[type="application/ld+json"]');
      if (!ld) return null;
      var m = /"softwareVersion"\s*:\s*"([^"]+)"/.exec(ld.textContent);
      return m ? m[1] : null;
    } catch (e) {
      return null;
    }
  }

  /** 版本号按数值段比较：返回 -1/0/1；无法解析时返回 0（视为不可比）。 */
  function compareVersions(a, b) {
    var pa = String(a || "").replace(/^v/i, "").split(".");
    var pb = String(b || "").replace(/^v/i, "").split(".");
    for (var i = 0; i < Math.max(pa.length, pb.length); i++) {
      var na = parseInt(pa[i], 10), nb = parseInt(pb[i], 10);
      if (isNaN(na) || isNaN(nb)) return 0;
      if (na !== nb) return na < nb ? -1 : 1;
    }
    return 0;
  }

  function readCache() {
    try {
      var cached = JSON.parse(localStorage.getItem(CACHE_KEY));
      if (!cached || Date.now() - cached.savedAt > CACHE_DURATION) return null;
      /* 缓存比页面自带版本还旧 → 作废，走网络重新拉取（见 pageVersion 注释）。
         相等或更新则照用缓存，省掉一次 API 调用。 */
      var pv = pageVersion();
      if (pv && cached.release && cached.release.tag_name &&
          compareVersions(cached.release.tag_name, pv) < 0) {
        return null;
      }
      return cached.release;
    } catch (e) {
      return null;
    }
  }

  function writeCache(release) {
    try {
      localStorage.setItem(
        CACHE_KEY,
        JSON.stringify({ savedAt: Date.now(), release: release })
      );
    } catch (e) {
      /* Local storage is optional. Download still works without it. */
    }
  }

  function loadLatestRelease() {
    var cachedRelease = readCache();
    if (cachedRelease) {
      try {
        applyRelease(cachedRelease);
        return;
      } catch (e) {
        /* fall through to network */
      }
    }

    var controller = typeof AbortController === "function" ? new AbortController() : null;
    var timeout = controller
      ? window.setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT)
      : null;
    var options = {
      headers: { Accept: "application/vnd.github+json" }
    };
    if (controller) options.signal = controller.signal;

    fetch(RELEASE_API, options)
      .then(function (response) {
        if (!response.ok) {
          throw new Error("GitHub API returned " + response.status);
        }
        return response.json();
      })
      .then(function (release) {
        applyRelease(release);
        writeCache(release);
      })
      .catch(function (error) {
        console.warn("Unable to resolve the latest DSHBox APK:", error);
        applyFallback();
      })
      .finally(function () {
        if (timeout !== null) window.clearTimeout(timeout);
      });
  }

  if (FLAVORS.some(function (flavor) {
    return (downloadButtons[flavor] || []).length > 0;
  })) {
    loadLatestRelease();
  }

  /* ---------------------------------------------------------
     3. Copy download link
     --------------------------------------------------------- */

  function flashButton(button, text, copiedStyle) {
    button.setAttribute("data-busy", "true");
    button.textContent = text;
    if (copiedStyle) button.classList.add("is-copied");
    window.setTimeout(function () {
      button.classList.remove("is-copied");
      button.removeAttribute("data-busy");
      button.textContent = t().copy;
    }, 2000);
  }

  copyButtons.forEach(function (button) {
    button.addEventListener("click", function () {
      var flavor = button.getAttribute("data-copy-flavor") === "gecko"
        ? "gecko"
        : "system";
      var url = currentApkUrls[flavor] || RELEASE_FALLBACK;
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard
          .writeText(url)
          .then(function () {
            flashButton(button, t().copied, true);
          })
          .catch(function () {
            flashButton(button, t().copyFailed, false);
          });
      } else {
        flashButton(button, t().copyFailed, false);
      }
    });
  });

  /* ---------------------------------------------------------
     4. Mobile navigation + header scroll state
     --------------------------------------------------------- */

  var navToggle = document.getElementById("nav-toggle");
  var siteNav = document.getElementById("site-nav");

  if (navToggle && siteNav) {
    navToggle.addEventListener("click", function () {
      var isOpen = siteNav.classList.toggle("is-open");
      navToggle.setAttribute("aria-expanded", isOpen ? "true" : "false");
    });

    siteNav.addEventListener("click", function (event) {
      if (event.target && event.target.tagName === "A") {
        siteNav.classList.remove("is-open");
        navToggle.setAttribute("aria-expanded", "false");
      }
    });
  }

  var header = document.querySelector(".site-header");
  function onScroll() {
    if (!header) return;
    header.classList.toggle("is-scrolled", window.scrollY > 8);
    if (pageDotButtons && pageDotButtons.length) {
      setActiveDot(currentSnapIndex());
    }
  }
  window.addEventListener("scroll", onScroll, { passive: true });
  onScroll();

  /* ---------------------------------------------------------
     5. Scroll reveal
     --------------------------------------------------------- */

  var reducedMotion =
    window.matchMedia &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches;

  var revealElements = Array.prototype.slice.call(
    document.querySelectorAll(".reveal")
  );

  if (reducedMotion || !("IntersectionObserver" in window)) {
    revealElements.forEach(function (el) {
      el.classList.add("is-visible");
    });
  } else {
    var observer = new IntersectionObserver(
      function (entries) {
        entries.forEach(function (entry) {
          if (entry.isIntersecting) {
            entry.target.classList.add("is-visible");
            observer.unobserve(entry.target);
          }
        });
      },
      { rootMargin: "0px 0px -8% 0px", threshold: 0.08 }
    );
    revealElements.forEach(function (el) {
      observer.observe(el);
    });
  }

  /* ---------------------------------------------------------
     6. Section navigator (right-side page dots)
     1.3.1：此处原为「整页翻页」——桌面按一次滚轮/PageDown 就翻到下一区块，
     并配合 CSS 的 scroll-snap-stop:always 在手机上「一次手势前进一格」。
     手机实测手指滑 100px、页面跳 545px，体验很差，故**整块移除翻页行为**，
     只保留右侧圆点作为**锚点快速跳转**（点击平滑滚到对应区块，并随滚动高亮）。
     --------------------------------------------------------- */

  var snapPages = Array.prototype.slice.call(
    document.querySelectorAll("[data-snap]")
  );

  var STR_PAGES = {
    en: ["Home", "Features", "Screenshots", "How it works", "Requirements", "Download", "FAQ"],
    zh: ["首页", "功能", "截图", "工作原理", "系统要求", "下载", "常见问题"]
  };

  var pageDotsNav = null;
  var pageDotButtons = [];
  /* reducedMotion 已在第 5 节（滚动显现）定义，此处复用同一变量 */

  function refreshDotLabels() {
    if (!pageDotButtons || !pageDotButtons.length) return;
    var names = document.documentElement.lang === "zh" ? STR_PAGES.zh : STR_PAGES.en;
    pageDotButtons.forEach(function (dot, index) {
      dot.setAttribute("aria-label", names[index] || String(index + 1));
    });
  }

  function setActiveDot(index) {
    pageDotButtons.forEach(function (dot, i) {
      dot.classList.toggle("is-active", i === index);
    });
  }

  /** 当前视口中心所在的区块索引（用于高亮圆点）。 */
  function currentSnapIndex() {
    var mid = window.scrollY + window.innerHeight / 2;
    var index = 0;
    snapPages.forEach(function (page, i) {
      var top = page.getBoundingClientRect().top + window.scrollY;
      if (top <= mid + 1) index = i;
    });
    return index;
  }

  /** 平滑滚动到指定区块（仅锚点跳转，不再"翻页"）。 */
  function goToSnapPage(index) {
    index = Math.max(0, Math.min(snapPages.length - 1, index));
    snapPages[index].scrollIntoView({
      behavior: reducedMotion ? "auto" : "smooth",
      block: "start"
    });
    setActiveDot(index);
  }

  if (snapPages.length > 1) {
    pageDotsNav = document.createElement("nav");
    pageDotsNav.className = "page-dots";
    pageDotsNav.setAttribute("aria-label", "Page navigation");
    snapPages.forEach(function (page, index) {
      var dot = document.createElement("button");
      dot.type = "button";
      dot.addEventListener("click", function () {
        goToSnapPage(index);
      });
      pageDotsNav.appendChild(dot);
      pageDotButtons.push(dot);
    });
    document.body.appendChild(pageDotsNav);
    refreshDotLabels();
    setActiveDot(currentSnapIndex());

    /* 随滚动高亮当前区块（用 rAF 节流，避免滚动时频繁回调） */
    var dotTick = false;
    window.addEventListener(
      "scroll",
      function () {
        if (dotTick) return;
        dotTick = true;
        window.requestAnimationFrame(function () {
          setActiveDot(currentSnapIndex());
          dotTick = false;
        });
      },
      { passive: true }
    );

    /* 键盘：Home/End 跳到首尾（保留无障碍能力，移除 PageUp/PageDown 的强制翻页） */
    window.addEventListener("keydown", function (event) {
      if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey) return;
      var active = document.activeElement;
      if (active && (active.tagName === "INPUT" || active.tagName === "TEXTAREA" ||
          active.tagName === "SELECT" || active.isContentEditable)) return;
      if (event.key === "Home") goToSnapPage(0);
      else if (event.key === "End") goToSnapPage(snapPages.length - 1);
    });
  }
})();
