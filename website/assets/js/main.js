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

  function resetReleasePlaceholders() {
    NOTES_FILES.forEach(function (section) {
      var badge = section.querySelector("[data-release-tag]");
      if (badge) badge.textContent = "-";
      var dateEl = section.querySelector("[data-release-date]");
      if (dateEl) {
        dateEl.textContent = "-";
        dateEl.hidden = false;
      }
      renderReleasePlaceholder(section);
      var link = section.querySelector("[data-release-link]");
      if (link) link.href = RELEASE_FALLBACK;
    });
    Array.prototype.forEach.call(
      document.querySelectorAll('[data-fact="dshVersion"]'),
      function (el) { el.textContent = "-"; }
    );
  }

  function applyFallback() {
    currentApkUrls = { system: RELEASE_FALLBACK, gecko: RELEASE_FALLBACK };
    releaseState = "fallback";
    resetReleasePlaceholders();
    renderDynamic();
  }

  /* ---------------------------------------------------------
     2b. 「最新版本变化」板块（从 Release 说明自动生成）
     ---------------------------------------------------------
     数据源为同一个 GitHub Releases API 的 body 字段（Markdown）。两处板块共用
     同一份解析结果，按当前界面语言显示完整更新说明，正文区域独立滚动；接口不可用
     或正文无法解析时显示 "-".

     解析保留更新说明中的标题、列表项、段落与常见行内格式；Release 的版本标题、
     安装包说明、下载/运行环境表格及页脚说明会被跳过。双语发布说明按内容是否
     含中文分流到中文或英文版本，单语说明过滤后为空时退回全部内容。 */

  var NOTES_FILES = Array.prototype.slice.call(
    document.querySelectorAll("aside[id^='whats-new']")
  );
  var lastRelease = null;

  /** 文本是否含中日韩统一表意文字（用于区分双语发布说明里的两种语种段落）。 */
  function isChineseText(text) {
    return /[\u4e00-\u9fff]/.test(String(text || ""));
  }

  /** 把常见行内 Markdown 渲染成 DOM 节点；所有文本通过 textContent 写入。 */
  function appendInline(parent, text) {
    var src = String(text || "");
    var pattern = /!\[([^\]]*)\]\([^)]*\)|\*\*([^*]+)\*\*|`([^`]+)`|\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)|\*([^*\n]+)\*/g;
    var lastIndex = 0;
    var match;
    while ((match = pattern.exec(src)) !== null) {
      if (match.index > lastIndex) {
        parent.appendChild(document.createTextNode(src.slice(lastIndex, match.index)));
      }
      if (match[1] !== undefined) {
        parent.appendChild(document.createTextNode(match[1]));
      } else if (match[2] !== undefined) {
        var strong = document.createElement("strong");
        strong.textContent = match[2];
        parent.appendChild(strong);
      } else if (match[3] !== undefined) {
        var code = document.createElement("code");
        code.textContent = match[3];
        parent.appendChild(code);
      } else if (match[4] !== undefined) {
        var link = document.createElement("a");
        link.href = match[5];
        link.target = "_blank";
        link.rel = "noopener";
        link.textContent = match[4];
        parent.appendChild(link);
      } else if (match[6] !== undefined) {
        var em = document.createElement("em");
        em.textContent = match[6];
        parent.appendChild(em);
      }
      lastIndex = pattern.lastIndex;
    }
    if (lastIndex < src.length) {
      parent.appendChild(document.createTextNode(src.slice(lastIndex)));
    }
  }

  /**
   * 把 Release 说明解析成按顺序排列的内容块。
   * 只保留版本标题之后的更新说明，跳过安装包表格、下载/运行环境说明与页脚内容。
   */
  function parseReleaseBlocks(body) {
    if (!body) return [];
    var source = String(body).replace(/<!--[\s\S]*?-->/g, "").replace(/\r\n?/g, "\n");
    var lines = source.split("\n");
    var blocks = [];

    function pushParagraph() {
      if (!paragraph.length) return;
      var text = paragraph.join(" ").trim();
      paragraph = [];
      if (text) {
        blocks.push({ type: "paragraph", text: text, lang: isChineseText(text) ? "zh" : "en" });
      }
    }

    var paragraph = [];
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      var trimmed = line.trim();
      if (!trimmed) {
        pushParagraph();
        continue;
      }
      if (/^(?:-{3,}|\*{3,}|_{3,})$/.test(trimmed)) {
        pushParagraph();
        continue;
      }
      if (/^```/.test(trimmed)) {
        pushParagraph();
        var codeLines = [];
        i++;
        while (i < lines.length && !/^```/.test(lines[i].trim())) {
          codeLines.push(lines[i]);
          i++;
        }
        var codeText = codeLines.join("\n");
        blocks.push({ type: "code", text: codeText, lang: isChineseText(codeText) ? "zh" : "en" });
        continue;
      }
      var heading = trimmed.match(/^(#{1,6})\s+(.+)$/);
      if (heading) {
        pushParagraph();
        var headingText = heading[2].trim();
        blocks.push({
          type: "heading",
          level: Math.min(3, heading[1].length),
          text: headingText,
          lang: isChineseText(headingText) ? "zh" : "en"
        });
        continue;
      }
      if (trimmed.charAt(0) === "|") {
        pushParagraph();
        var tableLines = [];
        while (i < lines.length && lines[i].trim().charAt(0) === "|") {
          tableLines.push(lines[i].trim());
          i++;
        }
        i--;
        var rows = [];
        var tableHasChinese = false;
        tableLines.forEach(function (row) {
          if (/^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$/.test(row)) return;
          var cells = row.split("|");
          if (cells.length && cells[0].trim() === "") cells.shift();
          if (cells.length && cells[cells.length - 1].trim() === "") cells.pop();
          cells = cells.map(function (cell) { return cell.trim(); });
          if (isChineseText(row)) tableHasChinese = true;
          rows.push(cells);
        });
        if (rows.length) {
          blocks.push({ type: "table", rows: rows, lang: tableHasChinese ? "zh" : "en" });
        }
        continue;
      }
      var listMatch = line.match(/^(\s*)([-*+]|\d+[.)])\s+(.+)$/);
      if (listMatch) {
        pushParagraph();
        var depth = Math.min(3, Math.floor(listMatch[1].replace(/\t/g, "  ").length / 2));
        var marker = /^[-*+]$/.test(listMatch[2]) ? "\u2022" : listMatch[2];
        var itemText = listMatch[3].trim();
        blocks.push({
          type: "item",
          depth: depth,
          marker: marker,
          text: itemText,
          lang: isChineseText(itemText) ? "zh" : "en"
        });
        continue;
      }
      if (/^>\s?/.test(trimmed)) {
        pushParagraph();
        var quoteText = trimmed.replace(/^>\s?/, "").trim();
        if (quoteText) {
          blocks.push({ type: "paragraph", text: quoteText, lang: isChineseText(quoteText) ? "zh" : "en" });
        }
        continue;
      }
      if (/^\*\*[^*]+\*\*$/.test(trimmed)) {
        pushParagraph();
        var subheadingText = trimmed.replace(/^\*\*|\*\*$/g, "").trim();
        blocks.push({
          type: "subheading",
          text: subheadingText,
          lang: isChineseText(subheadingText) ? "zh" : "en"
        });
        continue;
      }
      paragraph.push(trimmed);
    }
    pushParagraph();
    var versionHeading = /(?:versionCode\s*\d+|\bv\d+\.\d+(?:\.\d+)?\b)/i;
    var boundaryHeading = /四个包|包说明|下载|安装|运行环境|资源包|packages?|download|install|runtime|assets|thanks/i;
    var hasVersionHeading = blocks.some(function (block) {
      return block.type === "heading" && block.level <= 2 && versionHeading.test(block.text);
    });
    if (hasVersionHeading) {
      var inNotes = false;
      var notesBlocks = [];
      blocks.forEach(function (block) {
        if (block.type === "heading" && block.level <= 2) {
          if (versionHeading.test(block.text)) {
            inNotes = true;
            return;
          }
          if (boundaryHeading.test(block.text)) {
            inNotes = false;
            return;
          }
          if (!inNotes) return;
          notesBlocks.push(block);
          return;
        }
        if (!inNotes || block.type === "table") return;
        notesBlocks.push(block);
      });
      blocks = notesBlocks;
    } else {
      blocks = blocks.filter(function (block) { return block.type !== "table"; });
    }
    return blocks;
  }

  /** 选择当前界面语言的内容块；单语说明过滤后为空时回退全部内容。 */
  function selectBlocksForLang(blocks, lang) {
    if (!blocks.length) return [];
    var wanted = blocks.filter(function (block) { return block.lang === lang; });
    return wanted.length ? wanted : blocks;
  }

  /** 渲染当前语言的 Release 更新说明内容块。 */
  function renderReleaseBlocks(list, blocks) {
    list.textContent = "";
    blocks.forEach(function (block) {
      var element;
      if (block.type === "heading") {
        element = document.createElement("div");
        element.className = "whats-new-heading";
        element.setAttribute("data-level", String(block.level || 2));
        appendInline(element, block.text);
      } else if (block.type === "subheading") {
        element = document.createElement("div");
        element.className = "whats-new-subheading";
        element.textContent = block.text;
      } else if (block.type === "item") {
        element = document.createElement("div");
        element.className = "whats-new-item";
        if (block.depth > 0) element.style.marginLeft = (block.depth * 1.1) + "em";
        var marker = document.createElement("span");
        marker.className = "whats-new-marker";
        marker.textContent = block.marker;
        var text = document.createElement("span");
        text.className = "whats-new-text";
        appendInline(text, block.text);
        element.appendChild(marker);
        element.appendChild(text);
      } else if (block.type === "table") {
        element = document.createElement("div");
        element.className = "whats-new-table-wrap";
        var table = document.createElement("table");
        table.className = "whats-new-table";
        if (block.rows.length) {
          var thead = document.createElement("thead");
          var headRow = document.createElement("tr");
          block.rows[0].forEach(function (cell) {
            var th = document.createElement("th");
            appendInline(th, cell);
            headRow.appendChild(th);
          });
          thead.appendChild(headRow);
          table.appendChild(thead);
          if (block.rows.length > 1) {
            var tbody = document.createElement("tbody");
            block.rows.slice(1).forEach(function (row) {
              var tr = document.createElement("tr");
              row.forEach(function (cell) {
                var td = document.createElement("td");
                appendInline(td, cell);
                tr.appendChild(td);
              });
              tbody.appendChild(tr);
            });
            table.appendChild(tbody);
          }
        }
        element.appendChild(table);
      } else if (block.type === "code") {
        element = document.createElement("pre");
        element.className = "whats-new-code";
        var code = document.createElement("code");
        code.textContent = block.text;
        element.appendChild(code);
      } else {
        element = document.createElement("p");
        element.className = "whats-new-paragraph";
        appendInline(element, block.text);
      }
      list.appendChild(element);
    });
    list.scrollTop = 0;
  }

  function renderReleasePlaceholder(section) {
    var list = section.querySelector("[data-release-list]");
    if (!list) return;
    list.textContent = "";
    var placeholder = document.createElement("div");
    placeholder.className = "whats-new-empty";
    placeholder.textContent = "-";
    list.appendChild(placeholder);
    list.scrollTop = 0;
  }

  function applyReleaseNotes(release) {
    var lang = document.documentElement.lang === "zh" ? "zh" : "en";
    var blocks = selectBlocksForLang(parseReleaseBlocks(release && release.body), lang);
    var tag = (release && release.tag_name) || "";
    var dateText = "";
    if (release && release.published_at) {
      var d = new Date(release.published_at);
      if (!isNaN(d.getTime())) {
        var locale = lang === "zh" ? "zh-CN" : "en-US";
        dateText = d.toLocaleDateString(locale, { year: "numeric", month: "long", day: "numeric" });
      }
    }

    NOTES_FILES.forEach(function (section) {
      var list = section.querySelector("[data-release-list]");
      var badge = section.querySelector("[data-release-tag]");
      var dateEl = section.querySelector("[data-release-date]");
      var link = section.querySelector("[data-release-link]");

      if (badge) badge.textContent = tag || "-";
      if (dateEl) {
        dateEl.textContent = dateText || "-";
        dateEl.hidden = false;
      }
      if (link) {
        link.href = release && release.html_url
          ? release.html_url
          : RELEASE_FALLBACK;
      }

      if (!blocks.length || !list) {
        renderReleasePlaceholder(section);
        section.removeAttribute("data-state");
        return;
      }
      renderReleaseBlocks(list, blocks);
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
