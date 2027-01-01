// Evaluated in the official page. Only visible page controls and content are used.
((request) => {
  "use strict";
  const origin = "https://www.xiaoheihe.cn";
  const home = origin + "/app/bbs/home";
  const postPath = /^\/app\/bbs\/link\/[A-Za-z0-9]{1,32}$/;
  const profilePath = /^\/app\/user\/profile\/[A-Za-z0-9_-]{1,80}$/;
  const topicPath = /^\/app\/topic\/link\/[A-Za-z0-9]{1,32}$/;
  const path = () => location.origin + location.pathname;
  const fail = error => ({error});
  const shown = e => {
    if (!e || !e.getClientRects().length ||
        (e.checkVisibility && !e.checkVisibility({checkOpacity: true, checkVisibilityCSS: true}))) return false;
    for (let n = e, depth = 0; n && depth < 32; n = n.parentElement, depth++) {
      const style = getComputedStyle(n);
      if (style.display === "none" || style.visibility === "hidden" || Number(style.opacity) <= 0.01) return false;
    }
    return true;
  };
  const inView = e => {
    if (!shown(e)) return false;
    const r = e.getBoundingClientRect();
    return r.right > 0 && r.bottom > 0 && r.left < innerWidth && r.top < innerHeight;
  };
  const link = (raw, pattern) => {
    try {
      const u = new URL(raw, location.href);
      return u.origin === origin && !u.username && !u.password && pattern.test(u.pathname)
        ? u.origin + u.pathname : null;
    } catch (_) { return null; }
  };
  const safeText = s => (s || "").trim();
  const sensitive = s => /微信|手机号|身份证|住址|联系方式|电话号码|银行卡|私信|加我QQ|加QQ|(?<!\d)1[3-9]\d{9}(?!\d)/i.test(s);
  const denied = /仅自己可见|仅作者可见|仅关注者可见|仅好友可见|仅粉丝可见|私密|非公开|无权访问|登录后可见|登录后查看|请先登录|好友可见|关注.*可见|粉丝可见|圈内可见|群.*可见|部分可见|不公开/;
  const omit = "nav,aside,footer,dialog,[role=dialog],.link-comment__list,.link-comment__comment-item," +
    ".comment-children-item,.bbs-link__related-recommend,[class*=recommend],[class*=advert],[class*=sponsor]";
  const bodyOmit = "button,input,textarea,select,script,style,svg,video,audio,iframe,header,footer,nav,aside,form,dialog," +
    "[contenteditable],[role=dialog],[role=navigation],[role=form],.link-comment__list,.link-comment__comment-item," +
    ".comment-children-item,.link-reply__main-box,[class*=avatar],[class*=account],[class*=profile]," +
    "[class*=user-info],[class*=user-card],a[href*='/app/user/']";
  const markers = "[role=status],[role=alert],[class*=badge],[class*=tag],[class*=status]," +
    "[class*=private],[class*=privacy],[class*=visible-range],[class*=restrict],[class*=empty]," +
    "[class*=post-lock],[aria-label*=可见],[title*=可见],[data-visibility]";
  const privateClasses = "[class*=private-post],[class*=post-private],[class*=post-lock],[class*=post-restricted]";
  const markerOmit = omit + ",.bbs-content__title,.bbs-content__content,.post__content,.image-text__content," +
    ".link-content__content,.link-content__text,.link-content__body,article,[class*=avatar],a[href*='/app/user/']";
  function visibility(node, profile = false) {
    const cards = ".hb-cpt__bbs-list-item,.profile-post-item,.user-profile__post-item,a.hb-cpt__bbs-content,a.bbs-content";
    const nodes = [...node.querySelectorAll(markers + "," + privateClasses)]
      .filter(n => shown(n) && !n.closest(markerOmit) && (!profile || !n.closest(cards)));
    // An unbounded or ambiguous visibility scan must never become public evidence.
    if (nodes.length > 128) return "RESTRICTED";
    const relevant = [node, ...nodes];
    let publicMark = false;
    for (const n of relevant) {
      const labels = ["aria-label", "title", "data-visibility"].map(k => safeText(n.getAttribute(k)));
      if (labels.some(label => denied.test(label) || /^(private|restricted|friends|followers)$/i.test(label)) ||
          n.matches(privateClasses) || (n.matches(markers) && denied.test(safeText(n.innerText).slice(0, 100))))
        return "RESTRICTED";
      const visibilityValue = safeText(n.getAttribute("data-visibility"));
      if (/^(公开|公开可见|所有人可见|public)$/i.test(visibilityValue)) publicMark = true;
    }
    return publicMark ? "PUBLIC" : "UNKNOWN";
  }
  function barrier() {
    if (location.origin !== origin ||
        !(path() === home || location.pathname === "/app/search/list" ||
          /^\/message\/home\/(comment|at)$/.test(location.pathname) || postPath.test(location.pathname) ||
          profilePath.test(location.pathname) || topicPath.test(location.pathname))) return "NAVIGATION";
    const dialogs = [...document.querySelectorAll("dialog[open],[role=dialog],.el-dialog")].filter(inView);
    const labels = dialogs.flatMap(d => [...d.querySelectorAll(".el-dialog__title,h1,h2,h3,[role=heading],button")]
      .filter(inView).map(n => safeText(n.innerText)));
    const notices = [...document.querySelectorAll("[role=alert],.el-message,.el-notification")].filter(inView);
    if ([...dialogs, ...notices].some(n => /操作过于频繁|访问过于频繁|请求过于频繁|操作频繁|访问频繁|请求频繁/.test(safeText(n.innerText).slice(0, 250))))
      return "RATE_LIMITED";
    if ([...document.querySelectorAll("iframe[title*=验证],[class*=captcha],[id*=captcha],[role=dialog][aria-label*=验证]")].some(inView) ||
        labels.some(t => /^(安全验证|人机验证|验证码)$/.test(t))) return "CHALLENGE";
    if (labels.some(t => /^(登录|登录小黑盒|小黑盒登录|扫码登录|短信登录|验证码登录)$/.test(t))) return "LOGIN_REQUIRED";
    if (dialogs.some(n => denied.test(safeText(n.innerText).slice(0, 250)))) return "PRIVATE";
    return null;
  }
  const blocked = barrier();
  if (blocked) return fail(blocked);
  if (!request || typeof request.op !== "string") return fail("INVALID");

  const sections = () => [...document.querySelectorAll("button.bbs-home__topic-item")]
    .filter(b => shown(b) && !b.disabled && b.getAttribute("aria-disabled") !== "true" && safeText(b.innerText));
  if (request.op === "account" || request.op === "openAccountMenu") {
    if (path() !== home && !postPath.test(location.pathname)) return fail("NAVIGATION");
    if (document.readyState === "loading") return fail("LOADING");
    const actions = [...document.querySelectorAll("nav .nav-content .nav-actions")].filter(shown);
    if (!actions.length) return fail("LOADING");
    if (actions.length !== 1) return fail("IDENTITY_UNVERIFIED");
    const users = [...actions[0].querySelectorAll(".nav-user")].filter(shown);
    const logins = [...actions[0].querySelectorAll("button.login-btn[type=button]")].filter(n =>
      shown(n) && !n.disabled && n.getAttribute("aria-disabled") !== "true" &&
      /^(登录|Login)$/.test(safeText(n.innerText)));
    if (!users.length) {
      if (logins.length > 1) return fail("IDENTITY_UNVERIFIED");
      return fail(logins.length === 1 ? "LOGIN_REQUIRED" : "LOADING");
    }
    if (users.length !== 1 || logins.length) return fail("IDENTITY_UNVERIFIED");
    const user = users[0];
    const triggers = [...user.querySelectorAll("button.nav-user-trigger[type=button][aria-haspopup=menu]")]
      .filter(n => shown(n) && n.closest(".nav-user") === user && !n.disabled &&
        n.getAttribute("aria-disabled") !== "true" && !n.closest("form"));
    if (!triggers.length) return fail("LOADING");
    if (triggers.length !== 1) return fail("IDENTITY_UNVERIFIED");
    const trigger = triggers[0];
    const avatars = [...trigger.querySelectorAll(".nav-user-avatar")].filter(shown);
    if (!avatars.length) return fail("LOADING");
    if (avatars.length !== 1) return fail("IDENTITY_UNVERIFIED");
    const expanded = trigger.getAttribute("aria-expanded");
    if (expanded !== "true" && expanded !== "false") return fail("LOADING");
    const menus = [...user.querySelectorAll(".nav-user-popover[role=menu][aria-label=用户菜单]")]
      .filter(n => shown(n) && n.closest(".nav-user") === user);
    if (menus.length > 1) return fail("IDENTITY_UNVERIFIED");
    // The closing transition can keep the menu visible briefly after aria-expanded changes.
    if (expanded === "false" && menus.length) return fail("LOADING");
    if (request.op === "openAccountMenu") {
      // Only this non-submitting avatar trigger may be clicked.
      if (expanded === "false") trigger.click();
      return {kind: "menu_opened"};
    }
    if (expanded === "false") return fail("MENU_CLOSED");
    if (!menus.length) return fail("LOADING");
    const menu = menus[0];
    const items = [...menu.querySelectorAll("button.nav-user-popover-item[role=menuitem]")]
      .filter(n => shown(n) && n.closest(".nav-user-popover") === menu);
    const homeItems = [];
    const logoutItems = [];
    for (const item of items) {
      const labels = [...item.querySelectorAll(".nav-user-popover-item-text")]
        .filter(n => shown(n) && n.closest("button.nav-user-popover-item") === item);
      if (labels.length > 1) return fail("IDENTITY_UNVERIFIED");
      const label = safeText(labels[0]?.innerText);
      if (label === "我的主页") homeItems.push(item);
      if (label === "退出登录") logoutItems.push(item);
    }
    const ids = [...menu.querySelectorAll(".nav-user-popover-id")]
      .filter(n => shown(n) && n.closest(".nav-user-popover") === menu);
    if (homeItems.length > 1 || logoutItems.length > 1) return fail("IDENTITY_UNVERIFIED");
    if (ids.length > 1) return fail("IDENTITY_UNVERIFIED");
    if (!homeItems.length || !logoutItems.length) return fail("LOADING");
    if (!ids.length) return fail("LOADING");
    if ([...homeItems, ...logoutItems].some(n => n.disabled || n.getAttribute("aria-disabled") === "true"))
      return fail("IDENTITY_UNVERIFIED");
    // The displayed ID is the value used by this menu's own profile route.
    const match = /^ID:\s*([A-Za-z0-9_-]{1,80})$/.exec(safeText(ids[0].innerText));
    if (match?.[1] === "--") return fail("LOADING");
    if (!match || !/[A-Za-z0-9]/.test(match[1])) return fail("IDENTITY_UNVERIFIED");
    return {kind: "account", profileUrl: origin + "/app/user/profile/" + match[1]};
  }
  if (request.op === "sectionLocation") {
    const url = link(location.href, topicPath);
    if (!url || sections().length) return fail("LOADING");
    return {kind: "sectionLocation", url};
  }
  if (request.op === "sections") {
    if (path() !== home) return fail("NAVIGATION");
    const all = [...new Set(sections().map(b => safeText(b.innerText)))];
    return all.length ? {kind: "sections", sections: all.slice(0, 40), truncated: all.length > 40} : fail("LOADING");
  }
  if (request.op === "openSearch") {
    if (path() !== home || typeof request.query !== "string" || !request.query.trim() || request.query.length > 100)
      return fail("INVALID");
    const input = document.querySelector(".search-input input.el-input__inner");
    const button = document.querySelector(".search-input button.search-input__action--search");
    if (!shown(input) || !shown(button)) return fail("STRUCTURE");
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, request.query);
    input.dispatchEvent(new Event("input", {bubbles: true}));
    button.click();
    return {kind: "navigation"};
  }
  if (request.op === "openSection") {
    if (path() !== home || typeof request.name !== "string") return fail("INVALID");
    const matches = sections().filter(b => safeText(b.innerText) === request.name);
    if (matches.length !== 1) return fail("STRUCTURE");
    matches[0].click();
    return {kind: "navigation"};
  }
  const imageHostDomain = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+max-c\.com$/;
  const imageHostLabel = /^(?:img|image|images|pic|pics|photo|photos)(?:heybox)?(?:-?[0-9]+)?$/;
  const nonPostImagePath = /(?:^|\/)(?:api|app|account|auth|login|oauth|users?|profile|private|personal|avatars?|comments?|covers?)(?=\/|[.;]|$)/i;
  const sensitiveKey = /(^|[-_])(sig(nature)?|sign|token|auth(orization)?|credential|key|session|cookie|policy|expires?|secret|jwt)($|[-_])|^x-(amz|goog)-|^x-oss-(?!process$)|access.?key|^(wssecret|wstime|hdnts|hdnea)$/i;
  const controls = /[\u0000-\u001f\u007f]/;
  const pathUrl = /[a-z][a-z0-9+.-]*:\/\//i;
  const nestedUrl = /(?:^|[=,;&|?])\s*(?:\/\/|(?:https?|data|blob|file|javascript):)/i;
  const queryTraversal = /(?:^|[=/,;&|?])\.\.?(?=[/,;&|?]|$)/;
  const encoded = /%[0-9a-f]{2}/i;
  const separators = /%(?:2f|5c|3f|23)/i;
  function safeQuery(raw) {
    let value = raw;
    for (let i = 0; i < 5; i++) {
      if (controls.test(value) || value.includes("\\") || pathUrl.test(value) ||
          nestedUrl.test(value) || queryTraversal.test(value) ||
          value.split(/[&;|?]/).some(part => sensitiveKey.test(part.split(/[=/]/, 1)[0].trim()))) return false;
      if (!encoded.test(value)) return true;
      value = decodeURIComponent(value);
    }
    return false;
  }
  // Only currentSrc may be returned. The native policy checks it again before fetching.
  function publicImage(image) {
    const raw = image.currentSrc;
    if (!raw || raw.length > 2048 || controls.test(raw)) return false;
    const parts = /^[a-z][a-z0-9+.-]*:\/\/([^/?#]*)([^?#]*)(?:\?([^#]*))?(#.*)?$/i.exec(raw);
    if (!parts || parts[1].includes("@") || parts[4] !== undefined) return false;
    try {
      const u = new URL(raw);
      if (u.protocol !== "https:" || u.username || u.password || u.port ||
          !imageHostDomain.test(u.hostname) || !imageHostLabel.test(u.hostname.split(".")[0])) return false;
      let path = parts[2];
      if (!path.startsWith("/")) return false;
      for (let i = 0; i < 5; i++) {
        if (pathUrl.test(path) || path.includes("\\") || separators.test(path) || controls.test(path) ||
            path.split("/").some(p => p === "." || p === "..")) return false;
        if (!encoded.test(path)) {
          return !nonPostImagePath.test(path) && (parts[3] === undefined || safeQuery(parts[3]));
        }
        path = decodeURIComponent(path);
      }
    } catch (_) {}
    return false;
  }

  const imageOmit = bodyOmit + ",[class*=cover],[class*=advert],[class*=banner],[class*=icon],[class*=recommend],[class*=sponsor]";
  const imageSizeOK = i => i.complete && i.naturalWidth >= 64 && i.naturalHeight >= 64 &&
    i.naturalWidth * i.naturalHeight <= 20000000 && Math.max(i.naturalWidth, i.naturalHeight) <= 40000;
  function omittedInCard(node, card) {
    for (let n = node; n && n !== card; n = n.parentElement) {
      if (n.matches(imageOmit)) return true;
    }
    return false;
  }
  function postImageEvidence(card) {
    if (!card.matches(".hb-cpt__bbs-list-item,.profile-post-item,.user-profile__post-item")) return false;
    return [...card.querySelectorAll(".hb-bbs-post .post__content img")].slice(0, 128).some(i => {
      if (i.closest(".hb-cpt__bbs-list-item,.profile-post-item,.user-profile__post-item") !== card ||
          !shown(i) || omittedInCard(i, card) || !imageSizeOK(i) || !publicImage(i)) return false;
      const url = new URL(i.currentSrc);
      return /^imgheybox[0-9]+\.max-c\.com$/.test(url.hostname) &&
        url.pathname.startsWith("/bbs/") && !/thumb/i.test(url.pathname);
    });
  }

  const postLink = a => link(a.href, postPath);
  function tags(card) {
    // A level badge also has "tag" in its class. Only explicit HTML tag links
    // qualify as post tags; a game link or a user badge is not a semantic tag.
    return [...new Set([...card.querySelectorAll("a[rel~=tag]")]
      .filter(n => shown(n) && !n.closest("[class*=level],[class*=badge],[class*=user],[class*=profile],.hb-level-tag," + omit))
      .map(n => safeText(n.innerText)).filter(t => t && t.length <= 50 && !sensitive(t)))].slice(0, 12);
  }
  function listing(scope, selector) {
    const links = [...scope.querySelectorAll(selector)].filter(a => shown(a) && !a.closest(omit));
    // A later copy can restrict an earlier one. Never select from a partial scan.
    if (links.length > 256) return fail("SCAN_LIMIT");
    const groups = new Map(), posts = [], restrictedUrls = [];
    for (const a of links) {
      const url = postLink(a);
      if (!url) continue;
      const card = a.closest(".hb-cpt__bbs-list-item,.profile-post-item,.user-profile__post-item") || a;
      if (!scope.contains(card) || card.closest(omit)) continue;
      const cardVisibility = visibility(card);
      const linkVisibility = card === a ? cardVisibility : visibility(a);
      const scopeVisibility = cardVisibility === "RESTRICTED" || linkVisibility === "RESTRICTED" ? "RESTRICTED" :
        cardVisibility === "PUBLIC" || linkVisibility === "PUBLIC" ? "PUBLIC" : "UNKNOWN";
      const previous = groups.get(url);
      if (!previous) groups.set(url, {a, card, visibility: scopeVisibility});
      else if (previous.visibility === "RESTRICTED" || scopeVisibility === "RESTRICTED")
        previous.visibility = "RESTRICTED";
      else if (scopeVisibility === "PUBLIC" && previous.visibility !== "PUBLIC")
        groups.set(url, {a, card, visibility: scopeVisibility});
    }
    for (const [url, group] of groups) {
      if (group.visibility === "RESTRICTED") { restrictedUrls.push(url); continue; }
      if (posts.length === 64) continue;
      const {a, card, visibility: scopeVisibility} = group;
      // Signed-in cards with unknown visibility disclose only their canonical ID.
      // Metadata may be obtained from the independently verified guest listing.
      const metadata = scopeVisibility === "PUBLIC" || request.anonymous === true;
      const title = metadata ? safeText(a.querySelector(".bbs-content__title")?.innerText).slice(0, 200) : "";
      const excerpt = metadata ? safeText(a.querySelector(".bbs-content__content")?.innerText).slice(0, 300) : "";
      if (sensitive(title + " " + excerpt)) continue;
      posts.push({url, title, excerpt, tags: metadata ? tags(card) : [], visibility: scopeVisibility,
        ...(metadata && postImageEvidence(card) ? {hasPostImage: true} : {})});
    }
    return {posts, restrictedUrls, scanComplete: true, truncated: groups.size - restrictedUrls.length > posts.length};
  }
  function emptyListing(scope) {
    return [...scope.querySelectorAll(".el-empty,.hb-cpt__empty")]
      .filter(n => shown(n) && !n.closest(omit)).some(n =>
        /暂无|没有相关|未找到|无相关|无结果|没有帖子|没有内容/.test(safeText(n.innerText).slice(0, 100)));
  }
  if (request.op === "search") {
    const u = new URL(location.href);
    if (location.pathname !== "/app/search/list" || typeof request.query !== "string" ||
        u.searchParams.get("q") !== request.query) return fail("NAVIGATION");
    const result = listing(document, "a.hb-cpt__bbs-content[href]");
    if (result.error) return result;
    return result.posts.length || result.restrictedUrls.length || emptyListing(document) ? {kind: "listing", ...result} : fail("LOADING");
  }
  if (request.op === "section") {
    const expected = link(request.url, topicPath);
    if (!expected || path() !== expected || sections().length) return fail("NAVIGATION");
    const result = listing(document, "a.hb-cpt__bbs-content[href]");
    if (result.error) return result;
    return result.posts.length || result.restrictedUrls.length || emptyListing(document) ? {kind: "listing", ...result} : fail("LOADING");
  }
  if (request.op === "profile") {
    const expected = link(request.url, profilePath);
    if (!expected || path() !== expected) return fail("NAVIGATION");
    const roots = [...document.querySelectorAll("#page-user-profile,.hb-user-profile,.user-profile")].filter(shown);
    const outer = roots.filter(r => !roots.some(other => other !== r && other.contains(r)));
    if (outer.length !== 1) return fail("LOADING");
    if (visibility(outer[0], true) === "RESTRICTED") return fail("PRIVATE");
    const result = listing(outer[0], "a.hb-cpt__bbs-content[href],a.bbs-content[href]");
    if (result.error) return result;
    return result.posts.length || result.restrictedUrls.length || emptyListing(outer[0]) ? {kind: "listing", ...result} : fail("LOADING");
  }

  // The official message page renders buttons, which navigate to a post with
  // root_comment_id and comment_id. Never derive a target from a display name.
  if (["notifications", "scrollNotifications", "openNotification"].includes(request.op)) {
    if (!/^(comment|at)$/.test(request.tab || "") ||
        location.pathname !== "/message/home/" + request.tab) return fail("NAVIGATION");
    const lists = [...document.querySelectorAll(".message-home__detail-list")].filter(shown);
    if (lists.length !== 1) return fail("LOADING");
    const rows = [...lists[0].querySelectorAll("button.comment-message-item")].filter(shown);
    if (!rows.length && !emptyListing(lists[0])) return fail("LOADING");
    const rowKey = row => {
      const fields = [".comment-message-item__username", ".comment-message-item__text", ".comment-message-item__preview"]
        .map(selector => [...row.querySelectorAll(selector)].filter(shown).map(n => safeText(n.innerText)).join(" "))
        .map(s => s.slice(0, 400));
      return fields.some(Boolean) ? JSON.stringify(fields) : safeText(row.innerText).slice(0, 1200);
    };
    const keys = rows.slice(0, 160).map(rowKey);
    const end = rows.length <= 160 && (emptyListing(lists[0]) ||
      [...lists[0].querySelectorAll("[class*=more], [role=status]")]
        .filter(shown).some(n => /^(没有更多了|已显示全部|暂无更多)$/.test(safeText(n.innerText))));
    if (request.op === "notifications") return {kind: "notifications", keys,
      truncated: rows.length > 160 || !end, count: rows.length, end};
    if (request.op === "scrollNotifications") {
      if (!rows.length || rows.length >= 160) return fail("SCAN_LIMIT");
      rows[rows.length - 1].scrollIntoView({block: "end", behavior: "auto"});
      return {kind: "notificationScroll"};
    }
    if (typeof request.key !== "string" || !request.key || keys.filter(k => k === request.key).length !== 1)
      return fail("TARGET_MISMATCH");
    const index = keys.indexOf(request.key), row = rows[index];
    if (!row || row.disabled || row.getAttribute("aria-disabled") === "true") return fail("TARGET_MISMATCH");
    row.click();
    return {kind: "navigation"};
  }
  if (request.op === "notificationLocation") {
    if (!postPath.test(location.pathname)) return fail("LOADING");
    const query = new URL(location.href).searchParams;
    const root = query.get("root_comment_id"), comment = query.get("comment_id");
    if (!/^[1-9][0-9]{0,19}$/.test(root || "") || !/^[1-9][0-9]{0,19}$/.test(comment || ""))
      return fail("TARGET_MISMATCH");
    return {kind: "notificationLocation", url: path(), root, comment};
  }
  if (request.op === "expandComment") {
    if (!postPath.test(location.pathname) || !/^[1-9][0-9]{0,19}$/.test(request.rootId || ""))
      return fail("INVALID");
    const rows = [...document.querySelectorAll("div.link-comment__comment-item[data-comment-id]")]
      .filter(n => shown(n) && n.getAttribute("data-comment-id") === request.rootId);
    if (rows.length !== 1) return fail("LOADING");
    const buttons = [...rows[0].querySelectorAll(".link-comment__comment-children.can-load button.comment-children__load-all")]
      .filter(n => shown(n) && n.closest(".link-comment__comment-item") === rows[0] && !n.disabled &&
        n.getAttribute("aria-disabled") !== "true");
    if (buttons.length !== 1 || !/^全部\s*[1-9]\d{0,2}\s*条回复$/.test(safeText(buttons[0].innerText)))
      return fail("TARGET_MISMATCH");
    buttons[0].click();
    return {kind: "navigation"};
  }

  if (request.op !== "detail") return fail("INVALID");
  const expected = link(request.url, postPath);
  if (!expected || path() !== expected) return fail("NAVIGATION");
  const roots = [...document.querySelectorAll(".hb-bbs-link__container")].filter(shown);
  if (roots.length !== 1) return fail("LOADING");
  const root = roots[0];
  if (visibility(root) === "RESTRICTED") return fail("PRIVATE");
  function authorOf(scope, comment = false) {
    const links = [...scope.querySelectorAll("a[href*='/app/user/profile/']")].filter(a => {
      if (!shown(a)) return false;
      if (comment) return a.closest(".link-comment__comment-item,.comment-children-item") === scope &&
        !a.closest(".comment-item__content,.link-comment__comment-content,.comment-item__comment-content,.children-item__comment-content");
      return !a.closest(omit) && (a.closest(".link-section-user,.link-user") ||
        a.querySelector(".link-section-user__name,.link-user__username"));
    });
    const urls = [...new Set(links.map(a => link(a.href, profilePath)).filter(Boolean))];
    return urls.length === 1 ? urls[0] : null;
  }
  const author = authorOf(root);
  if (!author) return fail("LOADING");
  function authorNameOf(scope, url, comment = false) {
    if (!url) return null;
    const names = [...scope.querySelectorAll("a[href*='/app/user/profile/']")].filter(a => {
      if (!shown(a) || link(a.href, profilePath) !== url) return false;
      return comment ? a.closest(".link-comment__comment-item,.comment-children-item") === scope &&
        !a.closest(".comment-item__content,.link-comment__comment-content,.children-item__comment-content") :
        !a.closest(omit) && (a.closest(".link-section-user,.link-user") ||
          a.querySelector(".link-section-user__name,.link-user__username"));
    }).map(a => safeText(a.innerText)).filter(n => n && n.length <= 80 && !/[\u0000-\u001f\u007f]/.test(n));
    const unique = [...new Set(names)];
    return unique.length === 1 ? unique[0] : null;
  }
  if (request.authorUrl && link(request.authorUrl, profilePath) !== author) return fail("AUTHOR_MISMATCH");
  const titleSelectors = [".section-title__content", "h1", "[itemprop=headline]", ".link-content__title",
    ".bbs-link__title", ".link__title", ".link-section-title", ".image-text__title"];
  const bodySelectors = [".image-text__content", ".hb-bbs-post .post__content", "[itemprop=articleBody]",
    ".link-content__content", ".link-content__text", ".link-content__body", ".link-content__desc",
    ".link-body__content", ".bbs-link__content", ".link__content", ".post-content", "article"];
  function pick(selectors, accepts = () => true) {
    for (const selector of selectors) {
      const nodes = [...root.querySelectorAll(selector)].filter(n => shown(n) && !n.closest(bodyOmit) && accepts(n));
      if (nodes.length > 1) return null;
      if (nodes.length === 1) return nodes[0];
    }
    return null;
  }
  const titleNode = pick(titleSelectors);
  function bound(body) {
    if (!titleNode) return false;
    const post = body.closest(".hb-bbs-post");
    if (post && body.matches(".post__content")) {
      const posts = [...root.querySelectorAll(".hb-bbs-post")].filter(shown);
      const bodies = [...post.querySelectorAll(".post__content")].filter(shown);
      if (posts.length !== 1 || posts[0] !== post || bodies.length !== 1 || bodies[0] !== body) return false;
      if (titleNode.closest(".hb-bbs-post") === post) return true;
      const container = body.closest(".post__container");
      if (container && post.contains(container) && container.contains(titleNode) &&
          [...post.querySelectorAll(".post__container")].filter(shown).length === 1) return true;
      const detail = post.closest(".hb-bbs-link__content");
      const details = [...root.querySelectorAll(".hb-bbs-link__content")].filter(shown);
      return !!detail && details.length === 1 && details[0] === detail && detail.contains(titleNode);
    }
    const container = body.closest(".image-text__container");
    if (container && root.contains(container) && container.contains(titleNode) &&
        [...root.querySelectorAll(".image-text__container")].filter(shown).length === 1) return true;
    const t = titleNode.closest(".hb-bbs-image-text"), b = body.closest(".hb-bbs-image-text");
    if (t || b) return !!t && t === b && root.contains(t);
    const ta = titleNode.closest("article"), ba = body.closest("article");
    if (ta || ba) return !!ta && ta === ba && root.contains(ta) &&
      [...root.querySelectorAll("article")].filter(shown).length === 1;
    if (body !== root && body.contains(titleNode)) return true;
    const parent = titleNode.parentElement;
    return !!parent && parent !== root && parent === body.parentElement && root.contains(parent) &&
      !parent.closest(bodyOmit) && [...parent.querySelectorAll(bodySelectors.join(","))].filter(shown).length === 1;
  }
  const bodyNode = pick(bodySelectors, bound);
  if (!titleNode || !bodyNode) return fail("LOADING");
  function textOf(node, skip, excluded = bodyOmit) {
    const parts = [];
    function walk(n) {
      if (n === skip) return;
      if (n.nodeType === Node.TEXT_NODE) { parts.push(n.textContent || ""); return; }
      if (n.nodeType !== Node.ELEMENT_NODE || n.matches(excluded) || !shown(n)) return;
      if (n.tagName === "BR") { parts.push("\n"); return; }
      const block = /^(P|DIV|SECTION|LI|H[1-6]|BLOCKQUOTE)$/.test(n.tagName);
      if (block) parts.push("\n");
      for (const child of n.childNodes) walk(child);
      if (block) parts.push("\n");
    }
    walk(node);
    return parts.join("").replace(/[^\S\n]+/g, " ").replace(/ *\n */g, "\n").replace(/\n{3,}/g, "\n\n").trim();
  }
  const title = textOf(titleNode).slice(0, 200), fullBody = textOf(bodyNode, titleNode);
  const body = fullBody.slice(0, 12000);
  if (!title || !body) return fail("LOADING");
  if (request.expectedTitle && title.replace(/\s+/g, " ").trim() !== request.expectedTitle.replace(/\s+/g, " ").trim())
    return fail("TARGET_MISMATCH");
  const expand = [...bodyNode.querySelectorAll("button,a,[role=button]")].filter(shown)
    .some(n => /^(展开全文|查看全文|查看更多|展开阅读)$/.test(safeText(n.innerText)));
  const bodyPartial = expand || Number(getComputedStyle(bodyNode).webkitLineClamp) > 0 || fullBody.length > 12000;
  const list = request.comments === true ? root.querySelector(".link-comment__list") : null;
  const commentsLoaded = !!list && shown(list) && list.getAttribute("aria-busy") !== "true" &&
    ![...list.querySelectorAll("[aria-busy=true],.el-skeleton")].some(shown);
  const comments = [], ids = new Set();
  const commentNoise = "button,input,textarea,select,script,style,svg,video,audio,iframe,header,footer,nav,aside,form,dialog," +
    "[contenteditable],[role=dialog],[role=navigation],[role=form],.link-reply__main-box," +
    "[class*=avatar],[class*=account],[class*=profile],[class*=user-info],[class*=user-card],a[href*='/app/user/']";
  const commentRows = ".link-comment__comment-item,.comment-children-item";
  const commentTextOmit = commentNoise.replace(",a[href*='/app/user/']", "") + "," + commentRows;
  const idOf = n => {
    const id = n.getAttribute("data-comment-id") || "";
    return /^[A-Za-z0-9_-]{1,80}$/.test(id) ? id : null;
  };
  function addComment(node, content, rootId, parentId) {
    const id = idOf(node);
    if (!content || !shown(content) || content.closest(commentNoise) || content.closest(commentRows) !== node) return;
    const text = textOf(content, null, commentTextOmit).slice(0, 800);
    if (!id || ids.has(id) || !text) return;
    ids.add(id);
    const authorUrl = authorOf(node, true);
    // An @ notification alone can point to a post. Require a visible profile link
    // explicitly rendered as a mention in this exact comment before triggering it.
    const mentions = [...content.querySelectorAll("a[href*='/app/user/profile/']")]
      .filter(a => shown(a) && /^[@＠]/.test(safeText(a.innerText)))
      .map(a => link(a.href, profilePath)).filter(Boolean)
      .map(url => url.slice(url.lastIndexOf("/") + 1));
    comments.push({id, rootId, parentId, authorUrl, authorName: authorNameOf(node, authorUrl, true),
      mentionedAccounts: [...new Set(mentions)], text});
  }
  if (commentsLoaded) {
    const focused = /^[1-9][0-9]{0,19}$/.test(request.rootId || "") &&
      /^[1-9][0-9]{0,19}$/.test(request.commentId || "");
    const rows = [...list.querySelectorAll("div.link-comment__comment-item[data-comment-id]")]
      .filter(n => shown(n) && !n.parentElement?.closest(commentRows) &&
        (!focused || idOf(n) === request.rootId)).slice(0, focused ? 2 : 6);
    for (const row of rows) {
      const rootId = idOf(row);
      if (!rootId) continue;
      const content = [...row.querySelectorAll(".comment-item__content,.link-comment__comment-content,.comment-item__comment-content")]
        .find(n => shown(n) && !n.closest(commentNoise) && n.closest(commentRows) === row);
      if (!content) continue;
      addComment(row, content, rootId, null);
      const allChildren = [...row.querySelectorAll("div.comment-children-item[data-comment-id]")]
        .filter(n => shown(n) && n.closest(".link-comment__comment-item") === row &&
          !n.parentElement?.closest(".comment-children-item"));
      const targetRows = focused ? allChildren.filter(n => idOf(n) === request.commentId) : [];
      const parentId = targetRows.length === 1 ? targetRows[0].getAttribute("data-parent-id") : null;
      let children;
      if (focused && request.history === true) {
        const targetIndex = allChildren.findIndex(n => idOf(n) === request.commentId);
        const chosen = new Set();
        if (targetIndex >= 0) {
          chosen.add(targetIndex);
          const parentIndex = allChildren.findIndex(n => idOf(n) === parentId);
          if (parentIndex >= 0 && parentIndex < targetIndex) chosen.add(parentIndex);
          for (let i = targetIndex - 1; i >= 0 && chosen.size < 23; i--) chosen.add(i);
        }
        children = allChildren.filter((_, i) => chosen.has(i));
      } else {
        children = allChildren.filter(n => !focused || idOf(n) === request.commentId ||
          (!!parentId && idOf(n) === parentId)).slice(0, focused ? 2 : 3);
      }
      for (const child of children) {
        const parent = child.getAttribute("data-parent-id");
        const childContent = [...child.querySelectorAll(".children-item__comment-content")]
          .find(n => shown(n) && !n.closest(commentNoise) && n.closest(commentRows) === child);
        addComment(child, childContent, rootId,
          parent && /^[A-Za-z0-9_-]{1,80}$/.test(parent) ? parent : null);
      }
    }
  }
  if (sensitive(title + " " + body) || comments.some(c => sensitive(c.text))) return fail("PRIVATE");
  const component = bodyNode.closest(".hb-bbs-image-text");
  const gallery = component ? [...component.querySelectorAll(".image-text__header-image .header-image__item-image")]
    .filter(e => e.closest(".hb-bbs-image-text") === component)
    .map(e => e.matches("img") ? e : e.querySelector("img")).filter(Boolean) : [];
  const images = [];
  let imageState = "none", scroll = null;
  if (request.images === true) {
    const candidates = [...new Set([...bodyNode.querySelectorAll("img"), ...gallery])].slice(0, 128);
    for (const i of candidates) {
      if (!shown(i) || i.closest(imageOmit) ||
          i.closest(".hb-bbs-post") !== bodyNode.closest(".hb-bbs-post") ||
          i.closest(".hb-bbs-image-text") !== component) continue;
      const validUrl = publicImage(i);
      // An unselected lazy image may have no currentSrc yet. Attribute presence only
      // establishes a real image element; no attribute URL is returned or fetched.
      const emptyPending = !i.currentSrc && (!i.complete || i.loading === "lazy") &&
        (i.hasAttribute("src") || i.hasAttribute("srcset"));
      const pending = !i.complete || (i.loading === "lazy" && !i.naturalWidth);
      if (emptyPending) {
        imageState = "not_ready";
        if (!inView(i) && !scroll) scroll = i;
      } else if (validUrl && imageSizeOK(i) && inView(i)) {
        if (!images.includes(i.currentSrc)) images.push(i.currentSrc);
      } else if (validUrl && (pending || (imageSizeOK(i) && !inView(i)))) {
        imageState = "not_ready";
        if (!inView(i) && !scroll) scroll = i;
      } else if (imageState === "none") imageState = "rejected";
    }
    if (images.length && (imageState !== "not_ready" || images.length >= 4)) imageState = "ready";
    else if (scroll && request.scrollImage === true) scroll.scrollIntoView({block: "center", behavior: "instant"});
  }
  return {kind: "detail", url: expected, authorUrl: author, authorName: authorNameOf(root, author),
    title, body, bodyPartial, commentsLoaded, comments,
    images: images.slice(0, 4), imageState};
})
