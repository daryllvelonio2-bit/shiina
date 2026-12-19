/*
 * Shiina mini app component library v1 (design draft sections 8.2, 8.3). Pages reference it via
 * https://lib.shiina.local/1/shiina-ui.js and https://lib.shiina.local/1/shiina-ui.css.
 * Plain-JS custom elements: no network, no libraries, no build step. Row values are always
 * inserted as text (textContent), never as HTML.
 *
 * ---- Bridge wire contract (implemented natively by MiniAppBridge) ----
 * Page -> native: ShiinaBridge.call(id, method, argsJson)
 *   id       a string unique within the page
 *   method   run | query | schema | undo | toast | share | openFile | pickFile
 *   argsJson one JSON object:
 *     run       {"action": "add", "params": {...}}   params by name; money as a major-unit
 *                                                   decimal (12.5), never cents
 *     query     {"sql": "SELECT ...", "args": [...]} args fill the ? placeholders in order
 *     schema    {}
 *     undo      {"batch": 12}                        undo one change batch
 *               {"table": "entries", "row": 34}      by-row undo: undo the batch that inserted
 *                                                    that _shiina_log row (rows carry no batch
 *                                                    number; the native side picks the newest
 *                                                    insert batch for tbl/row/op = insert)
 *     toast     {"text": "..."}
 *     share     {"text": "..."} or {"path": "a path relative to data/files/"}
 *     openFile  {"path": "..."}
 *     pickFile  {} or {"accept": "image/*"}
 * Native -> page: window.__shiinaReply(id, json); json is best sent as a JSON-text string
 * literal (an object literal is accepted too):
 *     {"ok": true, "value": ...} or {"ok": false, "error": {"code": "...", "detail": "..."}}
 *   On failure the Promise rejects with an Error whose code/detail are kept as-is (components
 *   swap a few codes for host-provided wording when showing them to people).
 *   Page-initiated run may also reply:
 *     needs_gesture  ask_shiina needs a just-tapped page (call it from a button click, e.g.
 *                    shiina-ask); page-initiated calls get this code
 *     busy           the previous ai action of this mini app is still running
 *     ai_timeout     an ai action waited too long for the model
 *   value shapes:
 *     run write actions (insert/update/delete), undo
 *                    {"batch": n, "op": "insert", "rows": [_id...], "note"?: "..."}
 *     run query/aggregate actions
 *                    {"columns": [...], "rows": [{col: val}...], "total": n}
 *                    (money as major-unit decimals)
 *     run other actions (ask_shiina, ai, script)
 *                    whatever native returns; components only check success
 *     query    [{col: val}...]   (stored values: money as integer hundredths of the major
 *                                 unit, 12.5 stored as 1250; at most 1,000 rows)
 *     schema   {"tables": ..., "actions": ...} -- same shape as app.json's two items
 *              (defaults omitted); actions this phone cannot run carry
 *              "unavailable": "reason-code" ("no_sandbox" when there is no sandbox)
 *     toast, share, openFile   null
 *     pickFile the path relative to data/files/ after saving; null when the user cancels
 * Data changed: native runs window.__shiinaChanged(); callbacks registered through
 * shiina.onChange(cb) are called one by one.
 * The host may inject before page scripts run: --shiina-bg/--shiina-fg/--shiina-accent/
 * --shiina-radius/--shiina-font on :root and window.shiinaStrings (fixed wording); both are
 * optional, the library carries defaults. When window.shiina already exists (probe mode, a
 * fake placed by the page), it is left alone and the components use it as-is.
 */
(function () {
  'use strict';
  if (window.__shiinaUiLoaded) return;
  window.__shiinaUiLoaded = true;

  // ---------------------------------------------------------------- bridge

  function bridgeError(code, detail) {
    var e = new Error(code + (detail ? ': ' + detail : ''));
    e.code = code;
    e.detail = detail || '';
    return e;
  }

  if (!window.shiina) {
    var pending = {};
    var seq = 0;
    var changeCallbacks = [];

    var call = function (method, args) {
      return new Promise(function (resolve, reject) {
        var id = 'm' + (++seq);
        pending[id] = { resolve: resolve, reject: reject };
        try {
          window.ShiinaBridge.call(id, method, JSON.stringify(args || {}));
        } catch (e) {
          delete pending[id];
          reject(bridgeError('no_bridge', String((e && e.message) || e)));
        }
      });
    };

    window.__shiinaReply = function (id, json) {
      var p = pending[id];
      if (!p) return;
      delete pending[id];
      var r;
      try {
        r = typeof json === 'string' ? JSON.parse(json) : json;
      } catch (e) {
        p.reject(bridgeError('bad_reply', String(e)));
        return;
      }
      if (r && r.ok) {
        p.resolve(r.value === undefined ? null : r.value);
      } else {
        var err = (r && r.error) || {};
        p.reject(bridgeError(err.code || 'error', err.detail || ''));
      }
    };

    window.__shiinaChanged = function () {
      changeCallbacks.slice().forEach(function (cb) {
        try { cb(); } catch (e) { console.error(e); }
      });
    };

    window.shiina = {
      __nativeBridge: true,
      run: function (action, params) { return call('run', { action: action, params: params || {} }); },
      query: function (sql, args) { return call('query', { sql: sql, args: args || [] }); },
      schema: function () { return call('schema', {}); },
      undo: function (batch) {
        return call('undo', batch !== null && typeof batch === 'object' ? batch : { batch: Number(batch) });
      },
      onChange: function (cb) {
        changeCallbacks.push(cb);
        return function () {
          var i = changeCallbacks.indexOf(cb);
          if (i >= 0) changeCallbacks.splice(i, 1);
        };
      },
      http: function (opts) { return call('http', opts || {}); },
      readFile: function (opts) {
        return call('readFile', typeof opts === 'string' ? { path: opts } : (opts || {}));
      },
      writeFile: function (opts) { return call('writeFile', opts || {}); },
      listFiles: function (opts) {
        return call('listFiles', typeof opts === 'string' ? { path: opts } : (opts || {}));
      },
      download: function (opts) { return call('download', opts || {}); },
      ui: {
        toast: function (text) { return call('toast', { text: String(text) }); },
        share: function (what) { return call('share', typeof what === 'string' ? { text: what } : (what || {})); },
        openFile: function (path) { return call('openFile', { path: path }); },
        pickFile: function (accept) { return call('pickFile', accept ? { accept: accept } : {}); },
      },
    };
  }

  var shiina = window.shiina;

  // ---------------------------------------------------------------- strings, formats

  // host-injected window.shiinaStrings: missing keys fall back to the English here
  var FALLBACK = {
    submit: 'Submit',
    saved: 'Saved',
    delete: 'Delete',
    confirmDelete: 'Delete?',
    deleted: 'Deleted',
    undo: 'Undo this',
    undone: 'Undone',
    empty: 'No data yet',
    byShiina: 'Added by Shiina',
    auto: 'Added automatically',
    imported: 'Imported',
    asked: 'Sent to Shiina',
    loadFailed: "Couldn't load",
    failed: 'Failed',
    chooseFile: 'Choose file',
    other: 'Other',
    prevMonth: 'Previous month',
    nextMonth: 'Next month',
    done: 'Done',
    cannotRun: "This phone can't run scripts",
    needsTap: 'Tap a button to hand this to Shiina',
    busy: 'Still working on the last one, try again in a moment',
    aiTimeout: 'No answer in time, please try again',
  };

  // error codes shown as text to people (others show detail as-is)
  var FRIENDLY = { needs_gesture: 'needsTap', busy: 'busy', ai_timeout: 'aiTimeout' };

  function S(key) {
    var m = window.shiinaStrings;
    var v = m && m[key];
    return typeof v === 'string' && v ? v : FALLBACK[key];
  }

  function lang() {
    return document.documentElement.lang || navigator.language || undefined;
  }

  function detailOf(e) {
    if (e && FRIENDLY.hasOwnProperty(e.code)) return S(FRIENDLY[e.code]);
    return (e && (e.detail || e.message)) || String(e);
  }

  function toast(text) {
    try {
      var p = shiina.ui && shiina.ui.toast && shiina.ui.toast(text);
      if (p && p.catch) p.catch(function () {});
    } catch (e) { /* a failed toast does not affect the operation itself */ }
  }

  /** create an element; text is always inserted as text. */
  function el(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined && text !== null) n.textContent = String(text);
    return n;
  }

  function isTimeMs(v) {
    return typeof v === 'number' && isFinite(v) && v > 1e11 && v < 1e14;
  }

  function fmtDateTime(ms) {
    return new Date(ms).toLocaleString(lang(), { year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
  }

  function fmtShortDate(ms) {
    return new Date(ms).toLocaleDateString(lang(), { month: 'numeric', day: 'numeric' });
  }

  function fmtNumber(v, digits) {
    var n = Number(v);
    if (!isFinite(n)) return String(v);
    return n.toLocaleString(lang(), digits === undefined
      ? { maximumFractionDigits: 2 }
      : { minimumFractionDigits: digits, maximumFractionDigits: digits });
  }

  /** display text for one cell: time columns (ms) become local time, bool columns become ✓ / ✗, everything else as-is (money is not divided here; the SQL already converted it to the major unit). */
  function cellText(types, col, v) {
    if (v === null || v === undefined) return '';
    var t = types[col];
    if (t === 'time' && isTimeMs(Number(v))) return fmtDateTime(Number(v));
    if (t === 'bool') return Number(v) ? '✓' : '✗';
    if (typeof v === 'object') return JSON.stringify(v);
    return String(v);
  }

  // ---------------------------------------------------------------- schema

  var schemaPromise = null;

  function schema() {
    if (!schemaPromise) {
      schemaPromise = Promise.resolve().then(function () { return shiina.schema(); }).then(function (s) {
        s = s || {};
        return { tables: s.tables || {}, actions: s.actions || {} };
      }, function (e) {
        schemaPromise = null; // retry next time
        throw e;
      });
    }
    return schemaPromise;
  }

  /** column name -> type; a given [table] wins for its columns, other tables follow first appearance. */
  function columnTypes(s, table) {
    var types = { _id: 'number', _created: 'time', _updated: 'time', _source: 'text' };
    var names = Object.keys(s.tables);
    if (table && s.tables[table]) names = [table].concat(names.filter(function (n) { return n !== table; }));
    names.slice().reverse().forEach(function (t) {
      var cols = (s.tables[t] && s.tables[t].columns) || {};
      Object.keys(cols).forEach(function (c) { types[c] = cols[c].type; });
    });
    return types;
  }

  function tableOfAction(s, action) {
    var a = action && s.actions[action];
    return a && a.table && s.tables[a.table] ? a.table : null;
  }

  /** the table name after the first top-level FROM of the SQL (outside parens and strings); null when it is not this app's table. */
  function tableOfSql(s, sql) {
    if (!sql) return null;
    var text = sql.replace(/'(?:[^']|'')*'/g, ' ');
    var out = '';
    var depth = 0;
    for (var i = 0; i < text.length; i++) {
      var ch = text[i];
      if (ch === '(') depth++;
      out += depth === 0 ? ch : ' ';
      if (ch === ')') depth = Math.max(0, depth - 1);
    }
    var m = /\bfrom\s+"?([A-Za-z_][A-Za-z0-9_]*)"?/i.exec(out);
    return m && s.tables[m[1]] ? m[1] : null;
  }

  /** turn a query action result into row objects: in {columns, rows}, rows may be objects or arrays. */
  function rowsOf(value) {
    if (Array.isArray(value)) return value;
    if (!value || !Array.isArray(value.rows)) return [];
    var cols = value.columns || [];
    return value.rows.map(function (r) {
      if (!Array.isArray(r)) return r;
      var o = {};
      cols.forEach(function (c, i) { o[c] = r[i]; });
      return o;
    });
  }

  function quoteIdent(name) {
    return '"' + String(name).replace(/"/g, '""') + '"';
  }

  // ---------------------------------------------------------------- re-query when the data changes

  var live = new Set();
  var hooked = false;
  var refreshTimer = 0;

  function watch(component) {
    live.add(component);
    if (hooked) return;
    hooked = true;
    try {
      shiina.onChange(function () {
        clearTimeout(refreshTimer);
        refreshTimer = setTimeout(function () {
          live.forEach(function (c) { if (c.isConnected) c.load(); });
        }, 30);
      });
    } catch (e) {
      console.warn('shiina.onChange unavailable', e);
    }
  }

  // ---------------------------------------------------------------- base class

  class Component extends HTMLElement {
    connectedCallback() {
      this._ready = true;
      if (this.live) watch(this);
      this.load();
    }

    disconnectedCallback() {
      live.delete(this);
    }

    attributeChangedCallback() {
      if (this._ready && this.isConnected) this.load();
    }

    attr(name) {
      var v = this.getAttribute(name);
      return v === null ? '' : v.trim();
    }

    /** fetch (fetchData) -> render; when a later request replies first, the earlier reply is dropped. Fetch and render errors are shown inside the component. */
    load() {
      var token = this._token = (this._token || 0) + 1;
      var self = this;
      Promise.resolve().then(function () { return self.fetchData(); }).then(function (data) {
        if (token === self._token) self.render(data);
      }).catch(function (e) {
        if (token !== self._token) return;
        console.warn(self.localName, e);
        // keep the error code attached: page mistakes (no_table, sql_error...) are identifiable at a glance
        var text = e && e.code ? e.code + (e.detail ? ': ' + e.detail : '') : detailOf(e);
        self.replaceChildren(el('div', 'mk-error', S('loadFailed') + ': ' + text));
      });
    }

    fetchData() { return null; }
  }

  function emptyBox(text) {
    return el('div', 'mk-empty', text || S('empty'));
  }

  // ---------------------------------------------------------------- shiina-source-badge

  function badgeLabel(source) {
    if (!source || source === 'user') return null;
    if (source.indexOf('shiina:') === 0 || source === 'mcp') return S('byShiina');
    if (source === 'import') return S('imported');
    return S('auto');
  }

  class ShiinaSourceBadge extends Component {
    static get observedAttributes() { return ['source', 'batch', 'table', 'row']; }

    render() {
      var label = badgeLabel(this.attr('source'));
      this.replaceChildren();
      this.hidden = !label;
      if (!label) return;
      var batch = this.attr('batch');
      var table = this.attr('table');
      var row = this.attr('row');
      var target = batch ? Number(batch) : (table && row ? { table: table, row: Number(row) } : null);

      var chip = el('button', 'mk-badge', label);
      chip.type = 'button';
      this.appendChild(chip);
      if (target === null) {
        chip.disabled = true;
        return;
      }
      var pop = el('span', 'mk-badge-pop');
      pop.hidden = true;
      var undo = el('button', 'mk-link', S('undo'));
      undo.type = 'button';
      pop.appendChild(undo);
      this.appendChild(pop);
      chip.addEventListener('click', function (ev) {
        ev.stopPropagation();
        pop.hidden = !pop.hidden;
      });
      undo.addEventListener('click', function (ev) {
        ev.stopPropagation();
        undo.disabled = true;
        shiina.undo(target).then(function () {
          pop.hidden = true;
          toast(S('undone'));
        }, function (e) {
          toast(S('failed') + ': ' + detailOf(e));
        }).then(function () { undo.disabled = false; });
      });
    }
  }

  function badgeFor(row, table) {
    var b = document.createElement('shiina-source-badge');
    b.setAttribute('source', String(row._source));
    if (table && row._id !== undefined && row._id !== null) {
      b.setAttribute('table', table);
      b.setAttribute('row', String(row._id));
    }
    return b;
  }

  // ---------------------------------------------------------------- shiina-list

  var PLACEHOLDER = /\{\{\s*([^{}\s]+)\s*\}\}/g;

  class ShiinaList extends Component {
    static get observedAttributes() { return ['query', 'action', 'item', 'delete']; }
    get live() { return true; }

    fetchData() {
      var self = this;
      return schema().then(function (s) {
        var action = self.attr('action');
        var rows = action ? shiina.run(action, {}).then(rowsOf) : shiina.query(self.attr('query'), []);
        return rows.then(function (r) {
          var table = tableOfAction(s, action) || tableOfAction(s, self.attr('delete')) || tableOfSql(s, self.attr('query'));
          return { rows: Array.isArray(r) ? r : [], table: table, types: columnTypes(s, table) };
        });
      });
    }

    render(d) {
      var self = this;
      var template = this.getAttribute('item');
      var del = this.attr('delete');
      if (!d.rows.length) {
        this.replaceChildren(emptyBox());
        return;
      }
      var list = el('ul', 'mk-list');
      d.rows.forEach(function (row) {
        var visible = Object.keys(row).filter(function (c) { return c.charAt(0) !== '_'; });
        var text = template
          ? template.replace(PLACEHOLDER, function (_, c) { return cellText(d.types, c, row[c]); })
          : visible.map(function (c) { return cellText(d.types, c, row[c]); }).filter(Boolean).join(' · ');

        var li = el('li', 'mk-row');
        var main = el('div', 'mk-row-main');
        var label = el('button', 'mk-row-text', text);
        label.type = 'button';
        main.appendChild(label);
        if (row._source !== undefined && row._source !== null) main.appendChild(badgeFor(row, d.table));
        if (del && row._id !== undefined && row._id !== null) main.appendChild(self.deleteButton(del, row._id));
        li.appendChild(main);

        // click to expand all columns of this row
        var details = el('dl', 'mk-row-details');
        details.hidden = true;
        visible.forEach(function (c) {
          details.appendChild(el('dt', null, c));
          details.appendChild(el('dd', null, cellText(d.types, c, row[c])));
        });
        li.appendChild(details);
        label.addEventListener('click', function () { details.hidden = !details.hidden; });
        list.appendChild(li);
      });
      this.replaceChildren(list);
    }

    /** delete takes two taps: the first turns it into "Delete?", the second tap within 3 seconds deletes. */
    deleteButton(action, id) {
      var b = el('button', 'mk-del', S('delete'));
      b.type = 'button';
      var timer = 0;
      b.addEventListener('click', function () {
        if (!b.classList.contains('mk-armed')) {
          b.classList.add('mk-armed');
          b.textContent = S('confirmDelete');
          timer = setTimeout(function () {
            b.classList.remove('mk-armed');
            b.textContent = S('delete');
          }, 3000);
          return;
        }
        clearTimeout(timer);
        b.disabled = true;
        shiina.run(action, { _id: id }).then(function () {
          toast(S('deleted'));
        }, function (e) {
          b.disabled = false;
          b.classList.remove('mk-armed');
          b.textContent = S('delete');
          toast(S('failed') + ': ' + detailOf(e));
        });
      });
      return b;
    }
  }

  // ---------------------------------------------------------------- shiina-form

  class ShiinaForm extends Component {
    static get observedAttributes() { return ['table', 'action', 'fields', 'labels']; }

    fetchData() { return schema(); }

    render(s) {
      var self = this;
      var tableName = this.attr('table') || tableOfAction(s, this.attr('action'));
      var table = s.tables[tableName];
      if (!table) throw bridgeError('no_table', tableName);
      var cols = table.columns || {};
      var fields = this.attr('fields') ? this.attr('fields').split(',').map(function (f) { return f.trim(); }).filter(Boolean) : Object.keys(cols);
      var labels = this.attr('labels') ? this.attr('labels').split(',').map(function (f) { return f.trim(); }) : [];
      var action = s.actions[this.attr('action')];

      var form = el('form', 'mk-form');
      var readers = [];
      fields.forEach(function (name, i) {
        var decl = cols[name];
        if (!decl) throw bridgeError('no_column', tableName + '.' + name);
        var field = self.input(name, decl, labels[i] || name);
        form.appendChild(field.node);
        readers.push(field);
      });
      // Not .mk-error: a hidden, empty error box must not read as a component load failure (the probe collects .mk-error nodes).
      var error = el('div', 'mk-form-error');
      error.hidden = true;
      var submit = el('button', 'mk-primary', (action && action.title) || S('submit'));
      submit.type = 'submit';
      form.appendChild(error);
      form.appendChild(submit);

      form.addEventListener('submit', function (ev) {
        ev.preventDefault();
        if (!form.reportValidity()) return;
        var params = {};
        try {
          readers.forEach(function (r) {
            var v = r.read();
            if (v !== undefined) params[r.name] = v;
          });
        } catch (e) {
          error.hidden = false;
          error.textContent = detailOf(e);
          return;
        }
        submit.disabled = true;
        error.hidden = true;
        shiina.run(self.attr('action'), params).then(function () {
          form.reset();
          readers.forEach(function (r) { if (r.clear) r.clear(); });
          toast(S('saved'));
        }, function (e) {
          error.hidden = false;
          error.textContent = S('failed') + ': ' + detailOf(e);
        }).then(function () { submit.disabled = false; });
      });
      this.replaceChildren(form);
    }

    /** one input item: node goes into the form, read() gives the parameter value (undefined = leave out, use the column default). */
    input(name, decl, labelText) {
      var wrap = el('label', 'mk-field');
      var caption = el('span', 'mk-field-label', labelText);
      wrap.appendChild(caption);
      var def = decl.default;
      var plainDefault = def !== undefined && def !== null && def !== 'now' && def !== 'today' && typeof def !== 'object' ? def : undefined;
      var input;
      var read;
      var clear = null;

      switch (decl.type) {
        case 'bool':
          wrap.className = 'mk-field mk-switch';
          input = el('input');
          input.type = 'checkbox';
          input.defaultChecked = def === true || def === 1;
          read = function () { return input.checked; };
          break;
        case 'enum':
          input = el('select');
          if (!decl.required && plainDefault === undefined) input.appendChild(el('option', null, ''));
          (decl.values || []).forEach(function (v) {
            var o = el('option', null, v);
            o.value = v;
            if (v === plainDefault) o.defaultSelected = true;
            input.appendChild(o);
          });
          read = function () { return input.value === '' ? undefined : input.value; };
          break;
        case 'money':
        case 'number':
        case 'ref':
          input = el('input');
          input.type = 'number';
          input.step = decl.type === 'money' ? '0.01' : (decl.type === 'ref' ? '1' : 'any');
          input.inputMode = decl.type === 'ref' ? 'numeric' : 'decimal';
          if (plainDefault !== undefined) input.defaultValue = String(plainDefault);
          read = function () {
            if (input.value === '') return undefined;
            return decl.type === 'ref' ? parseInt(input.value, 10) : Number(input.value);
          };
          break;
        case 'time':
          input = el('input');
          input.type = 'datetime-local';
          read = function () { return input.value === '' ? undefined : input.value; };
          break;
        case 'date':
          input = el('input');
          input.type = 'date';
          if (plainDefault !== undefined) input.defaultValue = String(plainDefault);
          read = function () { return input.value === '' ? undefined : input.value; };
          break;
        case 'json':
          input = el('textarea');
          input.rows = 3;
          read = function () {
            if (input.value.trim() === '') return undefined;
            try { return JSON.parse(input.value); } catch (e) { throw bridgeError('bad_json', name); }
          };
          break;
        case 'file': {
          input = el('button', 'mk-secondary', S('chooseFile'));
          input.type = 'button';
          var path = null;
          var shown = el('span', 'mk-file-name');
          input.addEventListener('click', function () {
            shiina.ui.pickFile().then(function (p) {
              if (!p) return;
              path = p;
              shown.textContent = String(p).split('/').pop();
            }, function (e) { toast(S('failed') + ': ' + detailOf(e)); });
          });
          wrap.appendChild(input);
          wrap.appendChild(shown);
          read = function () {
            if (decl.required && !path) throw bridgeError('bad_params', name + ' is required');
            return path === null ? undefined : path;
          };
          clear = function () { path = null; shown.textContent = ''; };
          return { name: name, node: wrap, read: read, clear: clear };
        }
        default: // text and others
          input = el('input');
          input.type = 'text';
          if (plainDefault !== undefined) input.defaultValue = String(plainDefault);
          read = function () { return input.value === '' ? undefined : input.value; };
      }
      input.name = name;
      if (decl.required && decl.type !== 'bool') input.required = true;
      wrap.appendChild(input);
      return { name: name, node: wrap, read: read, clear: clear };
    }
  }

  // ---------------------------------------------------------------- shiina-stat

  class ShiinaStat extends Component {
    static get observedAttributes() { return ['query', 'label', 'format']; }
    get live() { return true; }

    fetchData() { return shiina.query(this.attr('query'), []); }

    render(rows) {
      var first = Array.isArray(rows) && rows.length ? rows[0] : null;
      var v = first ? first[Object.keys(first)[0]] : null;
      var format = this.attr('format') || 'number';
      var text;
      if (v === null || v === undefined || v === '') text = '—';
      else if (format === 'money') text = fmtNumber(v, 2); // the SQL already divided by 100.0; no conversion here
      else if (format === 'number') text = fmtNumber(v);
      else text = String(v);
      var box = el('div', 'mk-stat');
      box.appendChild(el('div', 'mk-stat-value', text));
      if (this.attr('label')) box.appendChild(el('div', 'mk-stat-label', this.attr('label')));
      this.replaceChildren(box);
    }
  }

  // ---------------------------------------------------------------- shiina-chart (canvas-drawn)

  var PIE_SLOTS = 8;

  function niceStep(span) {
    var raw = span / 4;
    var mag = Math.pow(10, Math.floor(Math.log10(raw)));
    var n = raw / mag;
    return (n <= 1 ? 1 : n <= 2 ? 2 : n <= 2.5 ? 2.5 : n <= 5 ? 5 : 10) * mag;
  }

  class ShiinaChart extends Component {
    static get observedAttributes() { return ['query', 'kind', 'x', 'y']; }
    get live() { return true; }

    connectedCallback() {
      super.connectedCallback();
      var self = this;
      if (!this._resize && window.ResizeObserver) {
        var lastWidth = 0;
        this._resize = new ResizeObserver(function () {
          if (self.clientWidth !== lastWidth) {
            lastWidth = self.clientWidth;
            self.draw();
          }
        });
        this._resize.observe(this);
      }
    }

    fetchData() {
      var self = this;
      return Promise.all([schema(), shiina.query(this.attr('query'), [])]).then(function (r) {
        var types = columnTypes(r[0], tableOfSql(r[0], self.attr('query')));
        var rows = Array.isArray(r[1]) ? r[1] : [];
        var xs = self.attr('x');
        var ys = self.attr('y');
        if (rows.length) {
          var keys = Object.keys(rows[0]);
          xs = xs || keys[0];
          ys = ys || keys[1] || keys[0];
        }
        return {
          xType: types[xs],
          points: rows.map(function (row) { return { x: row[xs], y: Number(row[ys]) || 0 }; }),
        };
      });
    }

    render(d) {
      this._data = d;
      this.replaceChildren();
      if (!d.points.length) {
        this.appendChild(emptyBox());
        return;
      }
      this._canvas = el('canvas', 'mk-chart-canvas');
      this._canvas.setAttribute('role', 'img');
      this._tip = el('div', 'mk-chart-tip');
      this.appendChild(this._canvas);
      this.appendChild(this._tip);
      this._legend = null;
      if (this.attr('kind') === 'pie') {
        this._legend = el('ul', 'mk-legend');
        this.appendChild(this._legend);
      }
      var self = this;
      this._canvas.addEventListener('click', function (ev) { self.tap(ev); });
      this.draw();
    }

    xLabel(x, short) {
      if ((this._data.xType === 'time' || this._data.xType === undefined) && isTimeMs(Number(x))) {
        return short ? fmtShortDate(Number(x)) : fmtDateTime(Number(x));
      }
      return x === null || x === undefined ? '' : String(x);
    }

    colors() {
      var cs = getComputedStyle(this);
      var get = function (n, f) { return cs.getPropertyValue(n).trim() || f; };
      var slots = [];
      for (var i = 1; i <= PIE_SLOTS; i++) slots.push(get('--mk-c' + i, '#888'));
      return {
        fg: get('--mk-fg', '#222'),
        bg: get('--mk-bg', '#fff'),
        accent: get('--mk-accent', '#2a78d6'),
        line: get('--mk-line', 'rgba(128,128,128,.3)'),
        font: get('--mk-font', 'sans-serif'),
        slots: slots,
      };
    }

    draw() {
      var d = this._data;
      var canvas = this._canvas;
      if (!d || !d.points.length || !canvas || !canvas.isConnected) return;
      var kind = this.attr('kind') || 'line';
      var w = Math.max(160, this.clientWidth || 300);
      var h = kind === 'pie' ? Math.min(220, Math.round(w * 0.6)) : 200;
      var dpr = window.devicePixelRatio || 1;
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
      canvas.style.width = w + 'px';
      canvas.style.height = h + 'px';
      var ctx = canvas.getContext('2d');
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, w, h);
      var c = this.colors();
      ctx.font = '11px ' + c.font;
      this._hits = [];
      this._pie = null;
      if (kind === 'pie') this.drawPie(ctx, w, h, c);
      else this.drawXY(ctx, w, h, c, kind === 'bar');
      canvas.setAttribute('aria-label', d.points.map(function (p) { return this.xLabel(p.x, true) + ' ' + fmtNumber(p.y); }, this).join(', '));
    }

    drawXY(ctx, w, h, c, bar) {
      var pts = this._data.points;
      var ys = pts.map(function (p) { return p.y; });
      var lo = Math.min(0, Math.min.apply(null, ys));
      var hi = Math.max(0, Math.max.apply(null, ys));
      if (hi === lo) hi = lo + 1;
      var step = niceStep(hi - lo);
      lo = Math.floor(lo / step) * step;
      hi = Math.ceil(hi / step) * step;

      // leave room on the left for the y-axis tick labels
      var ticks = [];
      for (var t = lo; t <= hi + step / 2; t += step) ticks.push(t);
      var padL = 8 + Math.max.apply(null, ticks.map(function (v) { return ctx.measureText(fmtNumber(v)).width; }));
      var padR = 12, padT = 10, padB = 24;
      var pw = w - padL - padR, ph = h - padT - padB;
      var yOf = function (v) { return padT + ph - (v - lo) / (hi - lo) * ph; };

      ctx.strokeStyle = c.line;
      ctx.lineWidth = 1;
      ctx.fillStyle = c.fg;
      ctx.globalAlpha = 0.7;
      ctx.textAlign = 'right';
      ctx.textBaseline = 'middle';
      ticks.forEach(function (v) {
        var y = Math.round(yOf(v)) + 0.5;
        ctx.beginPath();
        ctx.moveTo(padL, y);
        ctx.lineTo(w - padR, y);
        ctx.stroke();
        ctx.fillText(fmtNumber(v), padL - 6, y);
      });

      // x-axis: place by value when time/numeric and increasing, otherwise evenly spaced
      var numericX = !bar && pts.every(function (p, i) {
        return typeof p.x === 'number' && isFinite(p.x) && (i === 0 || p.x >= pts[i - 1].x);
      }) && pts[pts.length - 1].x > pts[0].x;
      var xOf;
      var slot = pw / pts.length;
      if (bar) xOf = function (i) { return padL + slot * (i + 0.5); };
      else if (numericX) {
        var x0 = pts[0].x, x1 = pts[pts.length - 1].x;
        xOf = function (i) { return padL + (pts[i].x - x0) / (x1 - x0) * pw; };
      } else xOf = function (i) { return pts.length === 1 ? padL + pw / 2 : padL + i / (pts.length - 1) * pw; };

      // x labels left to right; skip any that overlap the previous one
      ctx.textAlign = 'center';
      ctx.textBaseline = 'top';
      var self = this;
      var lastRight = -Infinity;
      pts.forEach(function (p, i) {
        var text = self.xLabel(p.x, true);
        var half = ctx.measureText(text).width / 2;
        var x = Math.min(w - padR - half, Math.max(padL + half, xOf(i)));
        if (x - half < lastRight + 8) return;
        ctx.fillText(text, x, h - padB + 6);
        lastRight = x + half;
      });
      ctx.globalAlpha = 1;

      if (bar) {
        var bw = Math.max(2, Math.min(48, slot - 2));
        ctx.fillStyle = c.accent;
        var base = yOf(0);
        pts.forEach(function (p, i) {
          var x = xOf(i) - bw / 2;
          var y = yOf(p.y);
          var top = Math.min(y, base), height = Math.max(1, Math.abs(base - y));
          ctx.beginPath();
          var r = Math.min(4, bw / 2, height);
          if (ctx.roundRect) ctx.roundRect(x, top, bw, height, p.y >= 0 ? [r, r, 0, 0] : [0, 0, r, r]);
          else ctx.rect(x, top, bw, height);
          ctx.fill();
          self._hits.push({ x0: xOf(i) - slot / 2, x1: xOf(i) + slot / 2, i: i });
        });
      } else {
        ctx.strokeStyle = c.accent;
        ctx.lineWidth = 2;
        ctx.lineJoin = 'round';
        ctx.beginPath();
        pts.forEach(function (p, i) {
          if (i === 0) ctx.moveTo(xOf(i), yOf(p.y));
          else ctx.lineTo(xOf(i), yOf(p.y));
        });
        ctx.stroke();
        if (pts.length <= 40) {
          ctx.fillStyle = c.accent;
          ctx.strokeStyle = c.bg;
          pts.forEach(function (p, i) {
            ctx.beginPath();
            ctx.arc(xOf(i), yOf(p.y), 4, 0, Math.PI * 2);
            ctx.fill();
            ctx.lineWidth = 2;
            ctx.stroke();
          });
        }
        pts.forEach(function (p, i) {
          var prev = i > 0 ? xOf(i - 1) : xOf(i) - 20;
          var next = i < pts.length - 1 ? xOf(i + 1) : xOf(i) + 20;
          self._hits.push({ x0: (prev + xOf(i)) / 2, x1: (next + xOf(i)) / 2, i: i });
        });
      }
    }

    drawPie(ctx, w, h, c) {
      var self = this;
      // negatives and 0 cannot be drawn in a pie; slices past 8 merge into "Other"
      var pts = this._data.points.filter(function (p) { return p.y > 0; });
      if (pts.length > PIE_SLOTS) {
        var sorted = pts.slice().sort(function (a, b) { return b.y - a.y; });
        var rest = sorted.slice(PIE_SLOTS - 1).reduce(function (s, p) { return s + p.y; }, 0);
        pts = sorted.slice(0, PIE_SLOTS - 1).concat([{ x: S('other'), y: rest, other: true }]);
      }
      var total = pts.reduce(function (s, p) { return s + p.y; }, 0);
      var r = Math.min(w, h) / 2 - 4;
      var cx = w / 2, cy = h / 2;
      var a = -Math.PI / 2;
      this._legend.replaceChildren();
      this._slices = [];
      pts.forEach(function (p, i) {
        var span = total ? p.y / total * Math.PI * 2 : 0;
        ctx.beginPath();
        ctx.moveTo(cx, cy);
        ctx.arc(cx, cy, r, a, a + span);
        ctx.closePath();
        ctx.fillStyle = c.slots[i % PIE_SLOTS];
        ctx.fill();
        if (pts.length > 1) {
          ctx.strokeStyle = c.bg;
          ctx.lineWidth = 2;
          ctx.stroke();
        }
        self._slices.push({ a0: a, a1: a + span, p: p });
        a += span;

        var li = el('li', 'mk-legend-item');
        var sw = el('span', 'mk-swatch');
        sw.style.background = c.slots[i % PIE_SLOTS];
        li.appendChild(sw);
        li.appendChild(el('span', 'mk-legend-name', p.other ? p.x : self.xLabel(p.x, true)));
        li.appendChild(el('span', 'mk-legend-value', fmtNumber(p.y) + ' · ' + Math.round(p.y / total * 100) + '%'));
        self._legend.appendChild(li);
      });
      this._pie = { cx: cx, cy: cy, r: r };
    }

    /** clicking the chart shows the clicked value on the line below. */
    tap(ev) {
      var rect = this._canvas.getBoundingClientRect();
      var x = ev.clientX - rect.left, y = ev.clientY - rect.top;
      var hit = null;
      if (this._pie) {
        var dx = x - this._pie.cx, dy = y - this._pie.cy;
        if (Math.sqrt(dx * dx + dy * dy) <= this._pie.r) {
          var ang = Math.atan2(dy, dx);
          if (ang < -Math.PI / 2) ang += Math.PI * 2;
          var s = (this._slices || []).filter(function (sl) { return ang >= sl.a0 && ang < sl.a1; })[0];
          if (s) hit = s.p;
        }
      } else {
        var h = (this._hits || []).filter(function (hh) { return x >= hh.x0 && x < hh.x1; })[0];
        if (h) hit = this._data.points[h.i];
      }
      this._tip.textContent = hit ? (hit.other ? hit.x : this.xLabel(hit.x, false)) + ': ' + fmtNumber(hit.y) : '';
    }
  }

  // ---------------------------------------------------------------- shiina-checklist

  class ShiinaChecklist extends Component {
    static get observedAttributes() { return ['table', 'done', 'label', 'update']; }
    get live() { return true; }

    fetchData() {
      var table = this.attr('table'), done = this.attr('done'), label = this.attr('label');
      var sql = 'SELECT _id, _source, ' + quoteIdent(label) + ' AS label, ' + quoteIdent(done) + ' AS done FROM ' +
        quoteIdent(table) + ' ORDER BY ' + quoteIdent(done) + ', _id DESC';
      return shiina.query(sql, []);
    }

    render(rows) {
      var self = this;
      if (!Array.isArray(rows) || !rows.length) {
        this.replaceChildren(emptyBox());
        return;
      }
      var list = el('ul', 'mk-list mk-checklist');
      rows.forEach(function (row) {
        var li = el('li', 'mk-row');
        var main = el('div', 'mk-row-main');
        var box = el('label', 'mk-check');
        var input = el('input');
        input.type = 'checkbox';
        input.checked = !!Number(row.done) || row.done === true;
        box.appendChild(input);
        box.appendChild(el('span', 'mk-check-text', row.label === null || row.label === undefined ? '' : String(row.label)));
        main.appendChild(box);
        if (row._source !== undefined && row._source !== null) main.appendChild(badgeFor(row, self.attr('table')));
        li.appendChild(main);
        li.classList.toggle('mk-done', input.checked);
        input.addEventListener('change', function () {
          var params = { _id: row._id };
          params[self.attr('done')] = input.checked;
          li.classList.toggle('mk-done', input.checked);
          input.disabled = true;
          shiina.run(self.attr('update'), params).then(null, function (e) {
            input.checked = !input.checked;
            li.classList.toggle('mk-done', input.checked);
            toast(S('failed') + ': ' + detailOf(e));
          }).then(function () { input.disabled = false; });
        });
        list.appendChild(li);
      });
      this.replaceChildren(list);
    }
  }

  // ---------------------------------------------------------------- shiina-calendar

  function pad2(n) { return (n < 10 ? '0' : '') + n; }
  function dayKey(d) { return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()); }

  /** date column values become yyyy-MM-dd: date columns already are, time columns are milliseconds. */
  function toDayKey(v) {
    if (v === null || v === undefined) return null;
    if (typeof v === 'string' && /^\d{4}-\d{2}-\d{2}/.test(v)) return v.slice(0, 10);
    var n = Number(v);
    return isFinite(n) && n > 0 ? dayKey(new Date(n)) : null;
  }

  class ShiinaCalendar extends Component {
    static get observedAttributes() { return ['query', 'date', 'label']; }
    get live() { return true; }

    fetchData() { return shiina.query(this.attr('query'), []); }

    render(rows) {
      var dateCol = this.attr('date'), labelCol = this.attr('label');
      var byDay = {};
      (Array.isArray(rows) ? rows : []).forEach(function (row) {
        var k = toDayKey(row[dateCol]);
        if (!k) return;
        var v = labelCol ? row[labelCol] : '';
        (byDay[k] = byDay[k] || []).push(v === null || v === undefined ? '' : String(v));
      });
      this._byDay = byDay;
      if (!this._month) {
        var now = new Date();
        this._month = new Date(now.getFullYear(), now.getMonth(), 1);
      }
      this.paint();
    }

    paint() {
      var self = this;
      var byDay = this._byDay;
      var month = this._month;
      var root = el('div', 'mk-cal');

      var head = el('div', 'mk-cal-head');
      var prev = el('button', 'mk-cal-nav', '‹');
      prev.type = 'button';
      prev.setAttribute('aria-label', S('prevMonth'));
      var next = el('button', 'mk-cal-nav', '›');
      next.type = 'button';
      next.setAttribute('aria-label', S('nextMonth'));
      head.appendChild(prev);
      head.appendChild(el('div', 'mk-cal-title', month.toLocaleDateString(lang(), { year: 'numeric', month: 'long' })));
      head.appendChild(next);
      root.appendChild(head);
      prev.addEventListener('click', function () { self.shift(-1); });
      next.addEventListener('click', function () { self.shift(1); });

      var grid = el('div', 'mk-cal-grid');
      // weeks start on Monday; weekday names follow the page language
      for (var w = 0; w < 7; w++) {
        grid.appendChild(el('div', 'mk-cal-wd', new Date(2024, 0, 1 + w).toLocaleDateString(lang(), { weekday: 'narrow' })));
      }
      var lead = (month.getDay() + 6) % 7;
      var days = new Date(month.getFullYear(), month.getMonth() + 1, 0).getDate();
      for (var i = 0; i < lead; i++) grid.appendChild(el('div', 'mk-cal-pad'));
      var today = dayKey(new Date());
      var detail = el('ul', 'mk-cal-detail');
      for (var day = 1; day <= days; day++) {
        (function (day) {
          var key = dayKey(new Date(month.getFullYear(), month.getMonth(), day));
          var items = byDay[key] || [];
          var cell = el('button', 'mk-cal-day');
          cell.type = 'button';
          if (key === today) cell.classList.add('mk-today');
          if (key === self._selected) cell.classList.add('mk-selected');
          cell.appendChild(el('span', 'mk-cal-num', day));
          items.slice(0, 2).forEach(function (t) { cell.appendChild(el('span', 'mk-cal-item', t || '•')); });
          if (items.length > 2) cell.appendChild(el('span', 'mk-cal-more', '+' + (items.length - 2)));
          cell.addEventListener('click', function () {
            self._selected = self._selected === key ? null : key;
            self.paint();
          });
          grid.appendChild(cell);
        })(day);
      }
      root.appendChild(grid);
      if (this._selected && byDay[this._selected]) {
        byDay[this._selected].forEach(function (t) { detail.appendChild(el('li', null, t)); });
        root.appendChild(detail);
      }
      this.replaceChildren(root);
    }

    shift(n) {
      this._month = new Date(this._month.getFullYear(), this._month.getMonth() + n, 1);
      this._selected = null;
      this.paint();
    }
  }

  // ---------------------------------------------------------------- shiina-empty、shiina-ask

  class ShiinaEmpty extends Component {
    static get observedAttributes() { return ['text']; }
    render() { this.replaceChildren(emptyBox(this.attr('text'))); }
  }

  class ShiinaAsk extends Component {
    static get observedAttributes() { return ['action', 'params']; }

    fetchData() { return schema(); }

    render(s) {
      var self = this;
      var name = this.attr('action');
      var action = s.actions[name];
      var b = el('button', 'mk-ask');
      b.type = 'button';
      b.appendChild(el('span', 'mk-ask-mark', 'Shiina'));
      b.appendChild(el('span', 'mk-ask-title', (action && action.title) || name));
      b.addEventListener('click', function () {
        var params;
        try {
          params = JSON.parse(self.attr('params') || '{}');
        } catch (e) {
          toast(S('failed') + ': params');
          return;
        }
        b.disabled = true;
        shiina.run(name, params).then(function () {
          toast(S('asked'));
        }, function (e) {
          toast(S('failed') + ': ' + detailOf(e));
        }).then(function () { b.disabled = false; });
      });
      this.replaceChildren(b);
    }
  }

  // ---------------------------------------------------------------- shiina-run

  /**
   * a button that runs a script action; its label is the action title; after running, toast the script note, or "Done" when there is none.
   * when the schema marks this action unavailable (no sandbox on this phone), the button is greyed out with the reason beside it and cannot be tapped (design draft section 7.5).
   * script actions only: ai-action buttons carry an "AI" mark (section 13) and are not this component's job; a wrong action name or a non-script action errors on the spot, visible in a probe run.
   */
  class ShiinaRun extends Component {
    static get observedAttributes() { return ['action', 'params']; }

    fetchData() { return schema(); }

    render(s) {
      var self = this;
      var name = this.attr('action');
      var action = s.actions[name];
      if (!action) throw bridgeError('no_action', name);
      if (action.kind !== 'script') throw bridgeError('not_script', name + ' is ' + action.kind);
      var b = el('button', 'mk-secondary mk-run', action.title || name);
      b.type = 'button';
      if (action.unavailable) {
        b.disabled = true;
        var why = el('span', 'mk-run-why', S('cannotRun'));
        this.replaceChildren(b, why);
        return;
      }
      b.addEventListener('click', function () {
        var params;
        try {
          params = JSON.parse(self.attr('params') || '{}');
        } catch (e) {
          toast(S('failed') + ': params');
          return;
        }
        b.disabled = true;
        shiina.run(name, params).then(function (v) {
          toast((v && typeof v.note === 'string' && v.note) || S('done'));
        }, function (e) {
          toast(S('failed') + ': ' + detailOf(e));
        }).then(function () { b.disabled = false; });
      });
      this.replaceChildren(b);
    }
  }

  // ---------------------------------------------------------------- registration

  var defs = {
    'shiina-list': ShiinaList,
    'shiina-form': ShiinaForm,
    'shiina-stat': ShiinaStat,
    'shiina-chart': ShiinaChart,
    'shiina-checklist': ShiinaChecklist,
    'shiina-calendar': ShiinaCalendar,
    'shiina-empty': ShiinaEmpty,
    'shiina-ask': ShiinaAsk,
    'shiina-run': ShiinaRun,
    'shiina-source-badge': ShiinaSourceBadge,
  };
  Object.keys(defs).forEach(function (tag) {
    if (!customElements.get(tag)) customElements.define(tag, defs[tag]);
  });
})();
