// Fixed operations on the official editor. No network or page-supplied code.
((r) => {
  "use strict";
  const origin = "https://www.xiaoheihe.cn";
  const fail = () => ({error:"TARGET_MISMATCH"});
  const visible = n => !!n && !!n.getClientRects().length &&
    (!n.checkVisibility || n.checkVisibility({checkOpacity:true, checkVisibilityCSS:true}));
  const norm = s => (s || "").normalize("NFC").replace(/＠/g, "@").replace(/\s+/g, " ").trim();
  const id = s => /^[1-9][0-9]{0,19}$/.test(s || "");
  if (!r || location.origin !== origin || !/^\/app\/bbs\/link\/[A-Za-z0-9]{1,32}$/.test(location.pathname) ||
      origin + location.pathname !== r.url) return fail();
  const rows = ".link-comment__comment-item[data-comment-id],.comment-children-item[data-comment-id]";
  const rowId = n => n?.getAttribute("data-comment-id");
  const find = value => [...document.querySelectorAll(rows)].filter(n => visible(n) && rowId(n) === value);
  const profile = a => {
    try {
      const u = new URL(a.getAttribute("href"), origin);
      return u.origin === origin && /^\/app\/user\/profile\/[A-Za-z0-9_-]{1,80}$/.test(u.pathname) ? u.pathname : null;
    } catch (_) { return null; }
  };
  const author = row => {
    const links = [...row.querySelectorAll("a[href]")].filter(n => visible(n) && n.closest(rows) === row &&
      !n.closest(".comment-item__content,.children-item__comment-content,.link-comment__comment-content"));
    const profiles = [...new Set(links.map(profile).filter(Boolean))];
    return profiles.length === 1 ? profiles[0] : null;
  };
  const content = row => {
    const list = [...row.querySelectorAll(".comment-item__content,.link-comment__comment-content,.children-item__comment-content")]
      .filter(n => visible(n) && n.closest(rows) === row);
    return list.length === 1 ? list[0] : null;
  };
  const scopes = () => {
    const e = [...document.querySelectorAll(".link-reply__input.link-reply__editor .hb-editor")].filter(visible);
    if (e.length !== 1 || !e[0].isContentEditable) return null;
    const main = e[0].closest(".link-reply__main-box");
    return main && {editor:e[0], main, outer:main.closest(".link-comment__reply") || main};
  };
  const target = () => {
    if (!id(r.root) || !id(r.comment) || !r.author || !r.body) return null;
    const roots = find(r.root), comments = find(r.comment);
    if (roots.length !== 1 || comments.length !== 1) return null;
    const root = roots[0], row = comments[0], body = content(row);
    if (!root.contains(row) || !body || author(row) !== "/app/user/profile/" + r.author ||
        norm(body.innerText) !== norm(r.body)) return null;
    return {root, row, body};
  };
  const buttons = (scope, label, allowDisabled = false) => [...scope.outer.querySelectorAll("button,[role=button]")]
    .filter(n => visible(n) && norm(n.innerText || n.getAttribute("aria-label")) === label &&
      (allowDisabled || !n.disabled) && !n.closest("[inert],a[href]") &&
      (allowDisabled || !n.closest("[aria-disabled=true]")));
  const slot = "__elymBotHeyboxCommunity";
  const state = window[slot];
  const fingerprint = n => norm(n.innerText) + "\n" + (n.getAttribute("data-comment-id") || "");
  const quotes = scope => [...scope.outer.querySelectorAll("blockquote,q,[role=blockquote],[data-comment-id],div,p,span")]
    .slice(0, 1600).filter(n => visible(n) && !n.closest(rows + ",[contenteditable],button,a,form") &&
      !n.contains(scope.editor) && norm(n.innerText).length <= 800);
  const snapshot = scope => new Map(scope ? quotes(scope).map(n => [n, fingerprint(n)]) : []);
  const bound = (draft) => {
    const s = scopes(), t = target();
    if (!state || !s || !t || state.url !== r.url || state.comment !== r.comment ||
        state.root !== r.root || s.editor.textContent !== draft || state.row !== t.row) return null;
    const candidates = quotes(s).filter(n => state.before.get(n) !== fingerprint(n)).filter(n => {
      const text = norm(n.innerText), explicit = n.getAttribute("data-comment-id");
      if (explicit && explicit !== r.comment) return false;
      const names = [...n.querySelectorAll("a[href]")].filter(a => visible(a) && profile(a) === "/app/user/profile/" + r.author)
        .map(a => norm(a.innerText)).filter(Boolean);
      const uniqueBody = [...t.root.querySelectorAll(".children-item__comment-content,.comment-item__content")]
        .filter(n => visible(n) && norm(n.innerText) === norm(r.body)).length === 1 &&
        ![...t.root.querySelectorAll("button.comment-children__load-all")].some(visible);
      return (explicit === r.comment || names.length > 0 || uniqueBody) &&
        (text === norm(r.body) || names.some(name => text === norm(name + " " + r.body) ||
          text === norm("回复 " + name + " " + r.body)));
    });
    const leaves = candidates.filter(n => !candidates.some(other => other !== n && n.contains(other)));
    return leaves.length === 1 ? {scope:s, quote:leaves[0], target:t} : null;
  };
  const draftText = typeof r.text === "string" && r.text.length > 0 && r.text.length <= 1000 ? r.text : null;
  const rootMode = r.root == null && r.comment == null;
  const rootScope = () => {
    const s = scopes();
    if (!s || buttons(s, "取消", true).length || !s.main.contains(s.editor)) return null;
    return s;
  };
  if (r.op === "openReply") {
    const t = target(), s = scopes();
    if (!t || (s && s.editor.textContent.trim())) return fail();
    window[slot] = {url:r.url, root:r.root, comment:r.comment, row:t.row, before:snapshot(s), stage:"opened"};
    t.body.click();
    return {kind:"interaction", stage:"opened"};
  }
  if (r.op === "bindReply") {
    const b = bound("");
    if (!b || !state || !["opened","reopened"].includes(state.stage)) return fail();
    const send = buttons(b.scope, "发送", true);
    if (send.length !== 1 || !b.scope.main.contains(send[0])) return fail();
    if (state.stage === "opened" && !b.quote.getAttribute("data-comment-id") &&
        ![...b.quote.querySelectorAll("a[href]")].some(a => profile(a) === "/app/user/profile/" + r.author)) {
      const cancel = buttons(b.scope, "取消");
      if (cancel.length !== 1 || !b.scope.main.contains(cancel[0])) return fail();
      state.quote = b.quote; state.stage = "reset";
      cancel[0].click();
      return {kind:"interaction", stage:"reset"};
    }
    state.stage = "bound"; state.quote = b.quote; state.fingerprint = fingerprint(b.quote);
    return {kind:"interaction", stage:"bound"};
  }
  if (r.op === "reopen") {
    const t = target(), s = scopes();
    if (!state || state.stage !== "reset" || !t || state.row !== t.row ||
        (state.quote?.isConnected && visible(state.quote)) || (s && s.editor.textContent.trim())) return fail();
    state.before = snapshot(s); state.stage = "reopened";
    t.body.click();
    return {kind:"interaction", stage:"reopened"};
  }
  if (r.op === "prepare") {
    if (!draftText) return fail();
    const b = rootMode ? null : bound("");
    const s = rootMode ? rootScope() : b?.scope;
    if (!s || (!rootMode && (state.stage !== "bound" || state.quote !== b.quote ||
        state.fingerprint !== fingerprint(b.quote))) || s.editor.textContent !== "") return fail();
    const sends = buttons(s, "发送", true);
    if (sends.length !== 1 || !s.main.contains(sends[0])) return fail();
    s.editor.focus();
    if (document.activeElement !== s.editor || !document.execCommand("insertText", false, draftText) ||
        s.editor.textContent !== draftText) return fail();
    return {kind:"interaction", stage:"prepared"};
  }
  if (r.op === "submit") {
    if (!draftText || window[slot + "Audit"]) return fail();
    const b = rootMode ? null : bound(draftText);
    const s = rootMode ? rootScope() : b?.scope;
    if (!s || (!rootMode && (state?.stage !== "bound" || state.quote !== b.quote ||
        state.fingerprint !== fingerprint(b.quote)))) return fail();
    const sends = buttons(s, "发送");
    if (sends.length !== 1 || !s.main.contains(sends[0]) ||
        [...document.querySelectorAll("dialog[open],[role=dialog]")].some(visible)) return fail();
    const before = new Set([...document.querySelectorAll(rows)].map(rowId));
    window[slot + "Audit"] = {before, text:draftText, root:r.root, target:r.comment, account:r.account};
    sends[0].click();
    return {kind:"interaction", stage:"dispatched"};
  }
  if (r.op === "audit") {
    const audit = window[slot + "Audit"];
    if (!audit || audit.text !== draftText || audit.account !== r.account) return fail();
    const matches = [...document.querySelectorAll(rows)].filter(n => visible(n) && !audit.before.has(rowId(n)) &&
      author(n) === "/app/user/profile/" + r.account && norm(content(n)?.innerText) === norm(draftText) &&
      (audit.root == null ? n.matches(".link-comment__comment-item") :
        n.closest(".link-comment__comment-item")?.getAttribute("data-comment-id") === audit.root &&
        n.getAttribute("data-parent-id") === audit.target));
    return matches.length === 1 && id(rowId(matches[0])) ?
      {kind:"interaction", stage:"confirmed", id:rowId(matches[0])} : {kind:"interaction", stage:"unconfirmed"};
  }
  return fail();
})
