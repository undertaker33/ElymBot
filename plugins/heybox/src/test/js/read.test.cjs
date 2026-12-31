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
  click() { this.clicked = (this.clicked || 0) + 1; this.onClick?.(); }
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

test("only visible unique section buttons are returned", () => {
  const root = el("main", {}, cls("button", "bbs-home__topic-item", "A"),
    cls("button", "bbs-home__topic-item", "A"), el("button", {class: "bbs-home__topic-item", disabled: true}, "B"));
  root.childNodes[2].disabled = true;
  assert.deepEqual(run(origin + "/app/bbs/home", root, {op: "sections"}).sections, ["A"]);
});

test("account requires a uniquely linked avatar menu and own profile", () => {
  const avatar = el("button", {type: "button", "aria-controls": "accountMenu"}, cls("span", "avatar", "Avatar"));
  const logout = el("button", {}, "退出登录");
  const menu = el("div", {role: "menu", id: "accountMenu"}, el("a", {href: profileUrl("own")}, "我的主页"), logout);
  const nav = cls("div", "nav-links", avatar);
  const root = el("main", {}, el("nav", {}, nav), menu);
  menu.hidden = true;
  avatar.onClick = () => { menu.hidden = false; };
  assert.equal(run(origin + "/app/bbs/home", root, {op: "account"}).error, "IDENTITY_UNVERIFIED");
  assert.equal(run(origin + "/app/bbs/home", root, {op: "openAccountMenu"}).kind, "menu_opened");
  assert.equal(run(origin + "/app/bbs/home", root, {op: "account"}).profileUrl, profileUrl("own"));
  assert.equal(avatar.clicked, 1);
  assert.equal(logout.clicked, undefined);
  const other = el("a", {href: profileUrl("other")}, "Other");
  other.parentElement = menu;
  menu.childNodes.push(other);
  assert.equal(run(origin + "/app/bbs/home", root, {op: "account"}).error, "IDENTITY_UNVERIFIED");
});

test("unrelated nav avatars and independent logout menus never establish identity", () => {
  const unrelated = el("a", {class: "avatar", href: profileUrl("other")}, "Other");
  const menu = el("div", {role: "menu", id: "unrelatedMenu"},
    el("a", {href: profileUrl("own")}, "我的主页"), el("button", {}, "退出登录"));
  const root = el("main", {}, el("nav", {}, cls("div", "nav-links", unrelated)), menu);
  assert.equal(run(origin + "/app/bbs/home", root, {op: "account"}).error, "IDENTITY_UNVERIFIED");
  assert.equal(run(origin + "/app/bbs/home", root, {op: "openAccountMenu"}).error, "IDENTITY_UNVERIFIED");
  assert.equal(unrelated.clicked, undefined);
  const trigger = el("button", {"aria-controls": "differentMenu"}, cls("span", "avatar", "Avatar"));
  const second = el("main", {}, el("nav", {}, cls("div", "nav-links", trigger)), menu);
  assert.equal(run(origin + "/app/bbs/home", second, {op: "account"}).error, "IDENTITY_UNVERIFIED");
  assert.equal(run(origin + "/app/bbs/home", second, {op: "openAccountMenu"}).error, "IDENTITY_UNVERIFIED");
  assert.equal(trigger.clicked, undefined);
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
