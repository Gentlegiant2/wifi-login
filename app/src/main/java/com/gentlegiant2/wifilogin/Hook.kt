package com.gentlegiant2.wifilogin

/** Runs in every portal page before its own code and notes what the page sends and receives. */
const val HOOK = """
(function () {
  if (window.__cap) return; window.__cap = 1;
  function log(o) { try { Cap.log(JSON.stringify(o)); } catch (e) {} }
  function text(b) {
    if (b == null) return '';
    if (typeof b === 'string') return b;
    if (b instanceof URLSearchParams) return b.toString();
    if (b instanceof FormData) return new URLSearchParams(b).toString();
    return String(b);
  }
  var open = XMLHttpRequest.prototype.open, send = XMLHttpRequest.prototype.send,
      head = XMLHttpRequest.prototype.setRequestHeader;
  XMLHttpRequest.prototype.open = function (m, u) { this.__r = { kind: 'xhr', method: m, url: String(u), headers: [] }; return open.apply(this, arguments); };
  XMLHttpRequest.prototype.setRequestHeader = function (k) { if (this.__r) this.__r.headers.push(k); return head.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function (b) {
    var x = this, r = x.__r || { kind: 'xhr' };
    r.body = text(b);
    x.addEventListener('loadend', function () {
      r.status = x.status;
      try { r.response = (x.responseType === 'json' ? JSON.stringify(x.response) : x.responseText).slice(0, 20000); } catch (e) {}
      log(r);
    });
    return send.apply(this, arguments);
  };
  var f = window.fetch;
  if (f) window.fetch = function (i, o) {
    var r = { kind: 'fetch', method: (o && o.method) || (i && i.method) || 'GET', url: String((i && i.url) || i), body: text(o && o.body) };
    return f.apply(this, arguments).then(function (res) {
      r.status = res.status;
      res.clone().text().then(function (t) { r.response = t.slice(0, 20000); log(r); });
      return res;
    });
  };
  function form(el) { log({ kind: 'form', action: el.action, method: el.method, body: text(new FormData(el)) }); }
  document.addEventListener('submit', function (e) { form(e.target); }, true);
  var submit = HTMLFormElement.prototype.submit;
  HTMLFormElement.prototype.submit = function () { form(this); return submit.apply(this, arguments); };
  document.addEventListener('click', function (e) {
    var t = e.target.closest ? (e.target.closest('button,a,input,label') || e.target) : e.target;
    log({ kind: 'click', element: t.cloneNode(false).outerHTML, text: (t.innerText || '').slice(0, 80) });
  }, true);
  document.addEventListener('change', function (e) {
    var t = e.target;
    if (t && t.value && t.type !== 'checkbox' && t.type !== 'radio') Cap.typed(t.value);
  }, true);
})();
"""

/** The page as it looks now; also reports filled-in values so they can be blanked. */
const val SNAPSHOT = """
(function () {
  document.querySelectorAll('input,textarea').forEach(function (t) {
    if (t.value && t.type !== 'checkbox' && t.type !== 'radio' && t.type !== 'submit' && t.type !== 'button') Cap.typed(t.value);
  });
  return location.href + '\n' + document.documentElement.outerHTML;
})()
"""
