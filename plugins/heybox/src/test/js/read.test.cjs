const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const script = fs.readFileSync(path.join(__dirname, "../../main/resources/heybox/read.js"), "utf8");
const origin = "https://www.xiaoheihe.cn";

// A small DOM fixture for the selectors used by the read-only page extractor.
function simpleMatch(node, selector) {
  let rest = selector;
  const tag = rest.match(/^[a-z][a-z0-9-]*/i);
  if (tag) {
    if (node.tagName !== tag[0].toUpperCase()) return false;
    rest = rest.slice(tag[0].length);
  }
  while (rest) {
    let m;
    if ((m = rest.match(/^\.([\w-]+)/))) {
      if (!(node.attrs.class || "").split(/\s+/).includes(m[1])) return false;
    } else if ((m = rest.match(/^#([\w-]+)/))) {
      if (node.attrs.id !== m[1]) return false;
    } else if ((m = rest.match(/^\[([^\s~*=\]]+)(?:(~=|\*=|=)(?:'([^']*)'|"([^"]*)"|([^\]]+)))?\]/))) {
      const value = node.attrs[m[1]], expected = m[3] ?? m[4] ?? m[5];
      if (value == null || (m[2] === "=" && value !== expected) ||
          (m[2] === "*=" && !value.includes(expected)) ||
          (m[2] === "~=" && !value.split(/\s+/).includes(expected))) return false;
    } else return false;
    rest = rest.slice(m[0].length);
  }
  return true;
}
class Element {
  constructor(tag, attrs = {}, children = []) {
    this.tagName = tag.toUpperCase();
    this.nodeType = 1;
    this.attrs = attrs;
    this.parentElement = null;
    this.childNodes = [];
    this.hidden = false;
    for (const child of children) {
      const node = typeof child === "string" ? {nodeType: 3, textContent: child} : child;
      if (node.nodeType === 1) node.parentElement = this;
      this.childNodes.push(node);
    }
  }
  get innerText() {
    return this.childNodes.map(n => n.nodeType === 3 ? n.textContent : n.innerText).join("");
  }
  get href() { return this.attrs.href; }
  get currentSrc() { return this.attrs.src; }
  get complete() { return true; }
  get naturalWidth() { return 300; }
  get naturalHeight() { return 200; }
  getClientRects() { return this.hidden ? [] : [{}]; }
  getBoundingClientRect() { return {left: 0, top: 0, right: 100, bottom: 100}; }
  getAttribute(key) { return this.attrs[key] ?? null; }
  hasAttribute(key) { return Object.prototype.hasOwnProperty.call(this.attrs, key); }
  click() { this.clicked = (this.clicked || 0) + 1; this.onClick?.(); }
  scrollIntoView() { this.scrolled = (this.scrolled || 0) + 1; this.onScroll?.(); }
  matches(selectors) {
    return selectors.split(",").some(selector => {
      const parts = selector.trim().match(/(?:[^\s\[]|\[[^\]]*\])+/g) || [];
      if (!parts.length || !simpleMatch(this, parts[parts.length - 1])) return false;
      let ancestor = this.parentElement;
      for (let i = parts.length - 2; i >= 0; i--) {
        while (ancestor && !simpleMatch(ancestor, parts[i])) ancestor = ancestor.parentElement;
        if (!ancestor) return false;
        ancestor = ancestor.parentElement;
      }
      return true;
    });
  }
  closest(selector) {
    for (let n = this; n; n = n.parentElement) if (n.matches(selector)) return n;
    return null;
  }
  contains(node) {
    for (let n = node; n; n = n.parentElement) if (n === this) return true;
    return false;
  }
  querySelectorAll(selector) {
    const found = [];
    const visit = node => {
      for (const child of node.childNodes) {
        if (child.nodeType !== 1) continue;
        if (child.matches(selector)) found.push(child);
        visit(child);
      }
    };
    visit(this);
    return found;
  }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
}
const el = (tag, attrs, ...children) => new Element(tag, attrs, children);
const cls = (tag, name, ...children) => el(tag, {class: name}, ...children);
const postUrl = id => origin + "/app/bbs/link/" + id;
const profileUrl = id => origin + "/app/user/profile/" + id;
function run(url, root, request) {
  const context = {
    location: new URL(url), document: root, URL,
    Node: {TEXT_NODE: 3, ELEMENT_NODE: 1}, innerWidth: 400, innerHeight: 800,
    getComputedStyle: n => ({display: n.hidden ? "none" : "block", visibility: "visible", opacity: "1"}),
  };
  return JSON.parse(JSON.stringify(vm.runInNewContext(script, context)(request)));
}
function card(id, visibility, ...extra) {
  return el("div", {class: "hb-cpt__bbs-list-item", "data-visibility": visibility},
    el("a", {class: "hb-cpt__bbs-content", href: postUrl(id)},
      cls("span", "bbs-content__title", "Title " + id), ...extra));
}

test("notification navigation binds one visible official button and a locator", () => {
  const first = cls("button", "comment-message-item", "one");
  const second = cls("button", "comment-message-item", "two");
  const root = el("main", {}, cls("section", "message-home__detail-list", first, second));
  const url = origin + "/message/home/at";
  assert.deepEqual(run(url, root, {op:"notifications", tab:"at"}).keys, ["one", "two"]);
  assert.equal(run(url, root, {op:"openNotification", tab:"at", key:"two"}).kind, "navigation");
  assert.equal(second.clicked, 1);
  assert.equal(run(url, root, {op:"openNotification", tab:"at", key:"missing"}).error, "TARGET_MISMATCH");
  assert.equal(run(url, root, {op:"notifications", tab:"comment"}).error, "NAVIGATION");
  const located = run(postUrl("123") + "?root_comment_id=45&comment_id=67", root, {op:"notificationLocation"});
  assert.deepEqual(located, {kind:"notificationLocation", url:postUrl("123"), root:"45", comment:"67"});
  assert.equal(run(postUrl("123") + "?root_comment_id=45&comment_id=bad", root,
    {op:"notificationLocation"}).error, "TARGET_MISMATCH");
});

test("notification scanning covers more than eight visible rows and ignores changing times", () => {
  const rows = Array.from({length:12}, (_, i) => cls("button", "comment-message-item",
    cls("span", "comment-message-item__username", "user " + i),
    cls("span", "comment-message-item__text", "message " + i),
    cls("span", "comment-message-item__time", "just now")));
  const root = el("main", {}, cls("section", "message-home__detail-list", ...rows));
  const url = origin + "/message/home/comment";
  const keys = run(url, root, {op:"notifications", tab:"comment"}).keys;
  assert.equal(keys.length, 12);
  rows[10].childNodes[2].childNodes[0].textContent = "later";
  assert.deepEqual(run(url, root, {op:"notifications", tab:"comment"}).keys, keys);
  assert.equal(run(url, root, {op:"scrollNotifications", tab:"comment"}).kind, "notificationScroll");
  assert.equal(rows[11].scrolled, 1);
  assert.equal(run(url, root, {op:"openNotification", tab:"comment", key:keys[10]}).kind, "navigation");
  assert.equal(rows[10].clicked, 1);
});

test("community actions reject an unrelated origin and malformed targets", () => {
  const community = fs.readFileSync(path.join(__dirname, "../../main/resources/heybox/community.js"), "utf8");
  const runAction = vm.runInNewContext(community, {location:new URL("https://example.org/app/bbs/link/123"), URL});
  assert.equal(runAction({op:"submit", url:postUrl("123"), text:"test"}).error, "TARGET_MISMATCH");
});

test("synthetic new-comment editor dispatches once and confirms only the account's new row", () => {
  const source = fs.readFileSync(path.join(__dirname, "../../main/resources/heybox/community.js"), "utf8");
  const editor = cls("div", "hb-editor");
  editor.isContentEditable = true;
  editor.textContent = "";
  const input = cls("div", "link-reply__input link-reply__editor", editor);
  const send = cls("button", "", "发送");
  const main = cls("div", "link-reply__main-box", input, send);
  const root = el("main", {}, cls("div", "link-comment__reply", main));
  const document = root;
  editor.focus = () => { document.activeElement = editor; };
  document.execCommand = (op, _, text) => {
    if (op !== "insertText") return false;
    editor.textContent = text;
    return true;
  };
  const window = {};
  const action = vm.runInNewContext(source, {window, document, URL, location:new URL(postUrl("123"))});
  const args = {url:postUrl("123"), account:"42", text:"fixture"};
  assert.equal(action({...args, op:"prepare"}).stage, "prepared");
  assert.equal(action({...args, op:"submit"}).stage, "dispatched");
  assert.equal(send.clicked, 1);
  assert.equal(action({...args, op:"submit"}).error, "TARGET_MISMATCH");
  assert.equal(send.clicked, 1);
  assert.equal(action({...args, op:"audit"}).stage, "unconfirmed");
  const row = el("div", {class:"link-comment__comment-item", "data-comment-id":"7"},
    el("a", {href:profileUrl("42")}, "Name"), cls("div", "comment-item__content", "fixture"));
  row.parentElement = root;
  root.childNodes.push(row);
  assert.equal(action({...args, op:"audit"}).id, "7");
});

test("synthetic reply binds the exact root and requires a direct-parent receipt", () => {
  const source = fs.readFileSync(path.join(__dirname, "../../main/resources/heybox/community.js"), "utf8");
  const body = cls("div", "comment-item__content", "original");
  const target = el("div", {class:"link-comment__comment-item", "data-comment-id":"7"},
    el("a", {href:profileUrl("13")}, "Author"), body);
  const editor = cls("div", "hb-editor");
  editor.isContentEditable = true; editor.textContent = "";
  const input = cls("div", "link-reply__input link-reply__editor", editor);
  const send = cls("button", "", "发送");
  const main = cls("div", "link-reply__main-box", input, send);
  const doc = el("main", {}, target, cls("div", "link-comment__reply", main));
  const quote = el("div", {"data-comment-id":"7"}, "original");
  body.onClick = () => { quote.parentElement = main; main.childNodes.push(quote); };
  editor.focus = () => { doc.activeElement = editor; };
  doc.execCommand = (_, __, text) => { editor.textContent = text; return true; };
  const action = vm.runInNewContext(source, {window:{}, document:doc, URL, location:new URL(postUrl("123"))});
  const args = {url:postUrl("123"), account:"42", root:"7", comment:"7", author:"13",
    body:"original", text:"answer"};
  assert.equal(action({...args, op:"openReply", author:"99"}).error, "TARGET_MISMATCH");
  assert.equal(body.clicked, undefined);
  assert.equal(action({...args, op:"openReply"}).stage, "opened");
  assert.equal(action({...args, op:"bindReply"}).stage, "bound");
  assert.equal(action({...args, op:"prepare"}).stage, "prepared");
  assert.equal(action({...args, op:"submit"}).stage, "dispatched");
  const reply = el("div", {class:"comment-children-item", "data-comment-id":"8"},
    el("a", {href:profileUrl("42")}, "Me"), cls("p", "children-item__comment-content", "answer"));
  reply.parentElement = target; target.childNodes.push(reply);
  assert.equal(action({...args, op:"audit"}).stage, "unconfirmed");
  reply.attrs["data-parent-id"] = "7";
  assert.equal(action({...args, op:"audit"}).id, "8");
  assert.equal(send.clicked, 1);
});

test("only a visible profile link rendered as a mention in the comment is an observed mention", () => {
  const hidden = el("a", {href:profileUrl("hidden")}, "@Hidden");
  hidden.hidden = true;
  const comment = el("div", {class:"link-comment__comment-item", "data-comment-id":"7"},
    el("a", {href:profileUrl("13")}, "Author"),
    cls("div", "comment-item__content", "Hello ", el("a", {href:profileUrl("42")}, "@Me"),
      " @Plain ", el("a", {href:profileUrl("99")}, "Other"), hidden));
  const root = el("main", {}, cls("div", "hb-bbs-link__container",
    cls("div", "link-section-user", el("a", {href:profileUrl("12")}, "Post author")),
    cls("div", "hb-bbs-image-text", cls("h1", "section-title__content", "Title"),
      cls("div", "image-text__content", "Body")), cls("div", "link-comment__list", comment)));
  const detail = run(postUrl("123"), root, {op:"detail", url:postUrl("123"), comments:true});
  assert.deepEqual(detail.comments[0].mentionedAccounts, ["42"]);
  assert.equal(detail.comments[0].authorUrl, profileUrl("13"));
  assert.ok(detail.comments[0].text.includes("@Me"));
});

test("focused history retains ordered same-root predecessors and the target only", () => {
  const children = ["11", "12", "13", "14", "15"].map(id =>
    el("div", {class:"comment-children-item", "data-comment-id":id, "data-parent-id":"10"},
      el("a", {href:profileUrl("user" + id)}, "User " + id),
      cls("p", "children-item__comment-content", "Text " + id)));
  const comment = el("div", {class:"link-comment__comment-item", "data-comment-id":"10"},
    el("a", {href:profileUrl("root")}, "Root"), cls("div", "comment-item__content", "Root text"), ...children);
  const root = el("main", {}, cls("div", "hb-bbs-link__container",
    cls("div", "link-section-user", el("a", {href:profileUrl("12")}, "Post author")),
    cls("div", "hb-bbs-image-text", cls("h1", "section-title__content", "Title"),
      cls("div", "image-text__content", "Body")), cls("div", "link-comment__list", comment)));
  const detail = run(postUrl("123"), root, {op:"detail", url:postUrl("123"), comments:true,
    rootId:"10", commentId:"14", history:true});
  assert.deepEqual(detail.comments.map(c => c.id), ["10", "11", "12", "13", "14"]);
  assert.equal(detail.comments[4].parentId, "10");
});

test("only visible unique section buttons are returned", () => {
  const root = el("main", {}, cls("button", "bbs-home__topic-item", "A"),
    cls("button", "bbs-home__topic-item", "A"), el("button", {class: "bbs-home__topic-item", disabled: true}, "B"));
  root.childNodes[2].disabled = true;
  assert.deepEqual(run(origin + "/app/bbs/home", root, {op: "sections"}).sections, ["A"]);
});

const home = origin + "/app/bbs/home";
function accountFixture(id = "ID: own_1") {
  const trigger = el("button", {class: "nav-user-trigger", type: "button", "aria-haspopup": "menu", "aria-expanded": "false"},
    cls("span", "nav-user-avatar", "Avatar"));
  const homeButton = el("button", {class: "nav-user-popover-item", role: "menuitem", type: "button"},
    cls("span", "nav-user-popover-item-icon", "icon"),
    cls("span", "nav-user-popover-item-text", " 我的主页 "));
  const logout = el("button", {class: "nav-user-popover-item", role: "menuitem", type: "button"},
    cls("span", "nav-user-popover-item-icon", "icon"),
    cls("span", "nav-user-popover-item-text", "退出登录"));
  const idNode = cls("span", "nav-user-popover-id", id);
  const menu = el("div", {class: "nav-user-popover", role: "menu", "aria-label": "用户菜单"}, idNode, homeButton, logout);
  menu.hidden = true;
  const user = cls("div", "nav-user", trigger, menu);
  const actions = cls("div", "nav-actions", user);
  const unrelated = el("a", {class: "avatar", href: profileUrl("other")}, "Other");
  const root = el("main", {}, el("nav", {}, cls("div", "nav-content", cls("div", "nav-links", unrelated), actions)));
  trigger.onClick = () => { trigger.attrs["aria-expanded"] = "true"; menu.hidden = false; };
  return {root, actions, user, trigger, menu, idNode, homeButton, logout, unrelated};
}

test("account uses the unique visible ID inside the expanded account menu", () => {
  const f = accountFixture();
  assert.equal(run(home, f.root, {op: "account"}).error, "MENU_CLOSED");
  assert.equal(run(home, f.root, {op: "openAccountMenu"}).kind, "menu_opened");
  assert.equal(run(home, f.root, {op: "account"}).profileUrl, profileUrl("own_1"));
  assert.equal(f.trigger.clicked, 1);
  assert.equal(f.homeButton.clicked, undefined);
  assert.equal(f.logout.clicked, undefined);
  assert.equal(f.unrelated.clicked, undefined);
  assert.equal(run(home, f.root, {op: "openAccountMenu"}).kind, "menu_opened");
  assert.equal(f.trigger.clicked, 1);
});

test("unrelated navigation and menus cannot establish an account", () => {
  const unrelatedMenu = el("div", {class: "nav-user-popover", role: "menu", "aria-label": "用户菜单"},
    cls("span", "nav-user-popover-id", "ID: other"),
    el("button", {class: "nav-user-popover-item", role: "menuitem"}, "我的主页"),
    el("button", {class: "nav-user-popover-item", role: "menuitem"}, "退出登录"));
  const avatar = el("a", {class: "avatar", href: profileUrl("other")}, "Other");
  const root = el("main", {}, el("nav", {}, cls("div", "nav-content",
    cls("div", "nav-links", avatar), cls("div", "nav-actions"))), unrelatedMenu);
  assert.equal(run(home, root, {op: "account"}).error, "LOADING");
  assert.equal(run(home, root, {op: "openAccountMenu"}).error, "LOADING");
  assert.equal(avatar.clicked, undefined);
});

test("missing initialization, explicit login, ambiguity and placeholders are distinct", () => {
  const empty = el("main", {});
  assert.equal(run(home, empty, {op: "account"}).error, "LOADING");
  const login = el("button", {class: "login-btn", type: "button"}, "登录");
  const loggedOut = el("main", {}, el("nav", {}, cls("div", "nav-content", cls("div", "nav-actions", login))));
  assert.equal(run(home, loggedOut, {op: "account"}).error, "LOGIN_REQUIRED");
  assert.equal(run(home, loggedOut, {op: "openAccountMenu"}).error, "LOGIN_REQUIRED");
  assert.equal(login.clicked, undefined);
  const placeholder = accountFixture("ID: --");
  run(home, placeholder.root, {op: "openAccountMenu"});
  assert.equal(run(home, placeholder.root, {op: "account"}).error, "LOADING");
  for (const id of ["ID: ", "ID: a/b", "other", "ID: <bad>"]) {
    const f = accountFixture(id);
    run(home, f.root, {op: "openAccountMenu"});
    assert.equal(run(home, f.root, {op: "account"}).error, "IDENTITY_UNVERIFIED");
  }
  const f = accountFixture();
  run(home, f.root, {op: "openAccountMenu"});
  const duplicate = cls("span", "nav-user-popover-id", "ID: other");
  duplicate.parentElement = f.menu;
  f.menu.childNodes.push(duplicate);
  assert.equal(run(home, f.root, {op: "account"}).error, "IDENTITY_UNVERIFIED");
  const loading = accountFixture();
  loading.trigger.hidden = true;
  assert.equal(run(home, loading.root, {op: "account"}).error, "LOADING");
  const disabled = accountFixture();
  run(home, disabled.root, {op: "openAccountMenu"});
  disabled.homeButton.disabled = true;
  assert.equal(run(home, disabled.root, {op: "account"}).error, "IDENTITY_UNVERIFIED");
  const detached = accountFixture();
  detached.trigger.attrs["aria-expanded"] = "true";
  detached.menu.hidden = false;
  detached.menu.parentElement = detached.actions;
  detached.user.childNodes = detached.user.childNodes.filter(n => n !== detached.menu);
  detached.actions.childNodes.push(detached.menu);
  assert.equal(run(home, detached.root, {op: "account"}).error, "LOADING");
  assert.equal(detached.homeButton.clicked, undefined);
  assert.equal(detached.logout.clicked, undefined);
});

test("a closing transition delays reopening and only real menu text establishes identity", () => {
  const f = accountFixture();
  f.menu.hidden = false;
  assert.equal(run(home, f.root, {op: "openAccountMenu"}).error, "LOADING");
  assert.equal(f.trigger.clicked, undefined);
  f.menu.hidden = true;
  assert.equal(run(home, f.root, {op: "openAccountMenu"}).kind, "menu_opened");
  const extraLabel = cls("span", "nav-user-popover-item-text", "我的主页");
  extraLabel.parentElement = f.homeButton;
  f.homeButton.childNodes.push(extraLabel);
  assert.equal(run(home, f.root, {op: "account"}).error, "IDENTITY_UNVERIFIED");
  assert.equal(f.trigger.clicked, 1);
});

test("section location is accepted only on a topic page", () => {
  const root = el("main", {});
  const url = origin + "/app/topic/link/Topic1";
  assert.equal(run(url, root, {op: "sectionLocation"}).url, url);
  assert.equal(run(origin + "/app/bbs/home", root, {op: "sectionLocation"}).error, "LOADING");
});

test("search binds query, excludes level badges and preserves restricted scope", () => {
  const root = el("main", {}, card("A", "public",
    el("a", {rel: "tag"}, "Strategy"), el("a", {rel: "tag", class: "hb-level-tag"}, "Level 10")),
    card("B", "private"), card("C", ""));
  const result = run(origin + "/app/search/list?q=theme", root, {op: "search", query: "theme"});
  assert.deepEqual(result.posts.map(p => p.visibility), ["PUBLIC", "UNKNOWN"]);
  assert.deepEqual(result.restrictedUrls, [postUrl("B")]);
  assert.equal(result.posts[1].title, "");
  assert.deepEqual(result.posts[1].tags, []);
  assert.deepEqual(result.posts[0].tags, ["Strategy"]);
  const guest = run(origin + "/app/search/list?q=theme", root, {op: "search", query: "theme", anonymous: true});
  assert.equal(guest.posts[1].title, "Title C");
  assert.equal(run(origin + "/app/search/list?q=other", root, {op: "search", query: "theme"}).error, "NAVIGATION");
});

test("a restricted profile card does not hide the entire profile", () => {
  const root = el("main", {}, cls("div", "user-profile", card("A", "public"), card("B", "private")));
  const result = run(profileUrl("user"), root, {op: "profile", url: profileUrl("user")});
  assert.deepEqual(result.posts.map(p => p.visibility), ["PUBLIC"]);
  assert.deepEqual(result.restrictedUrls, [postUrl("B")]);
});

test("restricted duplicates win in either order before the result cap", () => {
  for (const pair of [["public", "private"], ["private", "public"]]) {
    const root = el("main", {}, card("A", pair[0]), card("A", pair[1]), card("B", "public"));
    const result = run(origin + "/app/search/list?q=theme", root, {op: "search", query: "theme"});
    assert.deepEqual(result.posts.map(p => p.url), [postUrl("B")]);
    assert.deepEqual(result.restrictedUrls, [postUrl("A")]);
    assert.equal(JSON.stringify(result.restrictedUrls).includes("Title"), false);
  }
  const many = Array.from({length: 66}, (_, i) => card("P" + i, "public"));
  const root = el("main", {}, ...many, card("P0", "private"));
  const result = run(origin + "/app/search/list?q=theme", root, {op: "search", query: "theme"});
  assert.equal(result.truncated, true);
  assert.deepEqual(result.restrictedUrls, [postUrl("P0")]);
  assert.equal(result.posts.some(p => p.url === postUrl("P0")), false);
});

test("an incomplete visibility scan never yields selectable candidates", () => {
  const root = el("main", {}, ...Array.from({length: 257}, (_, i) => card("P" + i, "public")));
  const result = run(origin + "/app/search/list?q=theme", root, {op: "search", query: "theme"});
  assert.equal(result.error, "SCAN_LIMIT");
  assert.equal(result.posts, undefined);
});

test("detail binds author and keeps roots, children and actual post images separate", () => {
  const comments = cls("div", "link-comment__list",
    el("div", {class: "link-comment__comment-item", "data-comment-id": "r1"},
      cls("span", "comment-item__content", "Root"),
      el("div", {class: "comment-children-item", "data-comment-id": "c1", "data-parent-id": "r1"},
        cls("span", "children-item__comment-content", "Child"))));
  const component = cls("div", "hb-bbs-image-text", cls("h1", "section-title__content", "Title"),
    cls("div", "image-text__content", "Body",
      el("img", {src: "https://imgheybox1.max-c.com/bbs/post.png"}),
      el("img", {class: "avatar", src: "https://imgheybox1.max-c.com/bbs/avatar.png"})));
  const root = el("main", {}, cls("div", "hb-bbs-link__container",
    cls("div", "link-section-user", el("a", {href: profileUrl("user")}, "Author")), component, comments));
  const result = run(postUrl("A"), root, {op: "detail", url: postUrl("A"), authorUrl: profileUrl("user"),
    comments: true, images: true});
  assert.equal(result.body, "Body");
  assert.deepEqual(result.comments.map(c => [c.id, c.rootId, c.parentId]), [["r1", "r1", null], ["c1", "r1", "r1"]]);
  assert.deepEqual(result.images, ["https://imgheybox1.max-c.com/bbs/post.png"]);
  assert.equal(run(postUrl("A"), root, {op: "detail", url: postUrl("A"), authorUrl: profileUrl("other")}).error,
    "AUTHOR_MISMATCH");
  assert.equal(run(postUrl("B"), root, {op: "detail", url: postUrl("A")}).error, "NAVIGATION");
});

test("hidden, editor, account and nested foreign child content cannot enter a comment", () => {
  const hidden = cls("span", "children-item__comment-content", "Hidden");
  hidden.hidden = true;
  const hiddenOnly = cls("span", "children-item__comment-content", "Invisible");
  hiddenOnly.hidden = true;
  const comments = cls("div", "link-comment__list",
    el("div", {class: "link-comment__comment-item", "data-comment-id": "r1"},
      cls("span", "comment-item__content", "Root"),
      el("div", {class: "comment-children-item", "data-comment-id": "c1"},
        hidden,
        cls("div", "link-reply__main-box", cls("span", "children-item__comment-content", "Editor")),
        cls("div", "user-card", cls("span", "children-item__comment-content", "Account")),
        cls("span", "children-item__comment-content", "Child",
          el("button", {}, "Reply"), cls("span", "avatar", "Avatar"),
          cls("div", "user-card", "Account"), el("span", {contenteditable: ""}, "Editor")),
        el("div", {class: "comment-children-item", "data-comment-id": "nested"},
          cls("span", "children-item__comment-content", "Foreign"))),
      el("div", {class: "comment-children-item", "data-comment-id": "c2"}, hiddenOnly)));
  const component = cls("div", "hb-bbs-image-text", cls("h1", "section-title__content", "Title"),
    cls("div", "image-text__content", "Body"));
  const root = el("main", {}, cls("div", "hb-bbs-link__container",
    cls("div", "link-section-user", el("a", {href: profileUrl("user")}, "Author")), component, comments));
  const result = run(postUrl("A"), root, {op: "detail", url: postUrl("A"), comments: true});
  assert.deepEqual(result.comments.map(c => [c.id, c.text]), [["r1", "Root"], ["c1", "Child"]]);
});

test("only a qualified body image in the same public card is a positive hint", () => {
  const image = (src, name = "") => el("img", {src, class: name});
  const content = (...images) => cls("div", "hb-bbs-post", cls("div", "post__content", ...images));
  const root = el("main", {},
    card("A", "public", content(image("https://imgheybox1.max-c.com/bbs/a.png"))),
    card("B", "public", content(image("https://imgheybox1.max-c.com/bbs/b.png", "avatar"))),
    card("C", "public", image("https://imgheybox1.max-c.com/bbs/cover.png", "cover")),
    card("D", "public", content(image("https://imgheybox1.max-c.com/bbs/d.png?token=x"))),
    card("E", "private", content(image("https://imgheybox1.max-c.com/bbs/e.png"))),
    card("F", "public", content(image("https://imgheybox1.max-c.com/bbs/thumb/f.png"))),
    card("G", "public", content(image("https://imgheybox1.max-c.com/other/g.png"))));
  const result = run(origin + "/app/search/list?q=theme", root, {op: "search", query: "theme"});
  assert.deepEqual(result.posts.map(p => [p.url, p.hasPostImage]), [
    [postUrl("A"), true], [postUrl("B"), undefined], [postUrl("C"), undefined], [postUrl("D"), undefined],
    [postUrl("F"), undefined], [postUrl("G"), undefined]
  ]);
  assert.equal(JSON.stringify(result).includes("max-c.com"), false);
});

test("read-image scrolling is limited to a qualified bound image and occurs after target checks", () => {
  const pending = el("img", {src: "https://imgheybox1.max-c.com/bbs/a.png"});
  Object.defineProperty(pending, "complete", {value: false});
  pending.getBoundingClientRect = () => ({left: 0, right: 100, top: 900, bottom: 1000});
  const rejected = el("img", {src: "https://imgheybox1.max-c.com/bbs/private/a.png"});
  const root = el("main", {}, cls("div", "hb-bbs-link__container",
    cls("div", "link-section-user", el("a", {href: profileUrl("user")}, "Author")),
    cls("div", "hb-bbs-image-text", cls("h1", "section-title__content", "Title"),
      cls("div", "image-text__content", "Body", rejected, pending))));
  const request = {op: "detail", url: postUrl("A"), authorUrl: profileUrl("user"), images: true, scrollImage: true};
  assert.equal(run(postUrl("A"), root, {...request, expectedTitle: "Other"}).error, "TARGET_MISMATCH");
  assert.equal(run(postUrl("A"), root, {...request, authorUrl: profileUrl("other")}).error, "AUTHOR_MISMATCH");
  const challenge = el("div", {role: "dialog"}, el("h2", {}, "安全验证"));
  challenge.parentElement = root;
  root.childNodes.push(challenge);
  assert.equal(run(postUrl("A"), root, request).error, "CHALLENGE");
  root.childNodes.pop();
  const detail = root.querySelector(".hb-bbs-link__container");
  detail.attrs["data-visibility"] = "private";
  assert.equal(run(postUrl("A"), root, request).error, "PRIVATE");
  delete detail.attrs["data-visibility"];
  assert.equal(pending.scrolled, undefined);
  const first = run(postUrl("A"), root, request);
  assert.equal(first.body, "Body");
  assert.equal(first.imageState, "not_ready");
  assert.deepEqual(first.images, []);
  assert.equal(pending.scrolled, 1);
  assert.equal(rejected.scrolled, undefined);
  run(postUrl("A"), root, {...request, scrollImage: false});
  run(postUrl("A"), root, {...request, images: false});
  assert.equal(pending.scrolled, 1);
});

test("qualify before limiting images and reject non-body and unsafe URLs", () => {
  const bad = Array.from({length: 8}, () => el("img", {src: "https://other.test/bbs/a.png"}));
  const good = Array.from({length: 5}, (_, i) => el("img", {src: "https://imgheybox1.max-c.com/bbs/p" + i + ".png"}));
  const root = el("main", {}, cls("div", "hb-bbs-link__container",
    cls("div", "link-section-user", el("a", {href: profileUrl("user")}, "Author")),
    cls("div", "hb-bbs-image-text", cls("h1", "section-title__content", "Title"),
      cls("div", "image-text__content", "Body", ...bad, ...good,
        cls("div", "link-comment__list", el("img", {src: "https://imgheybox1.max-c.com/bbs/comment.png"}))))));
  const result = run(postUrl("A"), root, {op: "detail", url: postUrl("A"), images: true});
  assert.equal(result.imageState, "ready");
  assert.deepEqual(result.images, good.slice(0, 4).map(i => i.currentSrc));
});

test("a profile root does not hide a qualified image inside its own post card", () => {
  const image = el("img", {src: "https://imgheybox1.max-c.com/bbs/a.png"});
  const root = el("main", {}, cls("div", "user-profile",
    el("div", {class: "profile-post-item", "data-visibility": "public"},
      el("a", {class: "bbs-content", href: postUrl("A")},
        cls("span", "bbs-content__title", "Title"),
        cls("div", "hb-bbs-post", cls("div", "post__content", image))))));
  const result = run(profileUrl("user"), root, {op: "profile", url: profileUrl("user")});
  assert.equal(result.posts[0].hasPostImage, true);
  image.attrs.class = "avatar";
  assert.equal(run(profileUrl("user"), root, {op: "profile", url: profileUrl("user")}).posts[0].hasPostImage, undefined);
});

test("empty currentSrc waits only for a bound declared lazy image without returning its attributes", () => {
  const image = el("img", {src: "https://imgheybox1.max-c.com/bbs/a.png", loading: "lazy"});
  Object.defineProperty(image, "currentSrc", {value: "", writable: true});
  Object.defineProperty(image, "loading", {value: "lazy"});
  image.getBoundingClientRect = () => ({left: 0, right: 100, top: 900, bottom: 1000});
  const root = el("main", {}, cls("div", "hb-bbs-link__container",
    cls("div", "link-section-user", el("a", {href: profileUrl("user")}, "Author")),
    cls("div", "hb-bbs-image-text", cls("h1", "section-title__content", "Title"),
      cls("div", "image-text__content", "Body", image))));
  const request = {op: "detail", url: postUrl("A"), images: true, scrollImage: true};
  const first = run(postUrl("A"), root, request);
  assert.equal(first.imageState, "not_ready");
  assert.deepEqual(first.images, []);
  assert.equal(image.scrolled, 1);
  assert.equal(image.attrs.src, "https://imgheybox1.max-c.com/bbs/a.png");
  image.currentSrc = "https://imgheybox1.max-c.com/bbs/a.png";
  image.getBoundingClientRect = () => ({left: 0, right: 100, top: 0, bottom: 100});
  assert.deepEqual(run(postUrl("A"), root, {...request, scrollImage: false}).images, [image.currentSrc]);
  image.currentSrc = "https://other.test/bbs/a.png";
  assert.equal(run(postUrl("A"), root, request).imageState, "rejected");
  assert.equal(image.scrolled, 1);
  image.currentSrc = "";
  delete image.attrs.src;
  assert.equal(run(postUrl("A"), root, request).imageState, "rejected");
});
