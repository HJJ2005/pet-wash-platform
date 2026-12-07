/* ============================================================
   毛孩洗护 · 管理端公共脚本
   页面用 <body data-page="users"> 声明身份
   ============================================================ */
(function () {
  'use strict';

  var API_BASE = (location.port === '5500') ? '' : 'http://127.0.0.1:5500';
  var K = { token: 'pw_admin_token', user: 'pw_admin_user', uid: 'pw_admin_uid' };
  var state = {
    token: localStorage.getItem(K.token) || '',
    user: localStorage.getItem(K.user) || '',
    uid: localStorage.getItem(K.uid) || ''
  };
  var PAGE = document.body.getAttribute('data-page') || 'overview';

  function $(id) { return document.getElementById(id); }
  function esc(v) {
    if (v === null || v === undefined || v === '') return '—';
    return String(v).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  // ---------------- 请求 ----------------
  function api(method, path, body) {
    var headers = {};
    if (state.token) headers['token'] = state.token;
    var opts = { method: method, headers: headers };
    if (body instanceof URLSearchParams) {
      opts.body = body;
    } else if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(body);
    }
    return fetch(API_BASE + path, opts).then(function (res) {
      return res.text().then(function (text) {
        var data;
        try { data = text ? JSON.parse(text) : null; } catch (e) { data = text; }
        if (res.status === 401) {
          clearAuth();
          showGate('登录状态已失效，请重新登录');
        }
        return { status: res.status, data: data };
      });
    }).catch(function () { return { status: 0, data: null }; });
  }

  function errText(r, fallback) {
    if (r.status === 0) return '网络异常，后端可能未启动';
    var m = r.data && (r.data.message || r.data.msg || r.data.error);
    return m || fallback || ('请求失败（' + r.status + '）');
  }

  // ---------------- Toast ----------------
  function toast(text, kind) {
    var box = $('toasts');
    if (!box) return;
    var el = document.createElement('div');
    el.className = 'toast' + (kind ? ' ' + kind : '');
    el.textContent = text;
    box.appendChild(el);
    setTimeout(function () {
      el.style.transition = 'opacity .25s'; el.style.opacity = '0';
      setTimeout(function () { el.remove(); }, 260);
    }, 2600);
  }

  // ---------------- 登录网关 ----------------
  function showGate(msg) {
    $('gate').classList.remove('hide');
    $('gateErr').textContent = msg || '';
  }

  function setAuth(d) {
    state.token = d.token || '';
    state.user = d.name || d.username || '';
    state.uid = d.userId || '';
    localStorage.setItem(K.token, state.token);
    localStorage.setItem(K.user, state.user);
    localStorage.setItem(K.uid, state.uid);
    $('gate').classList.add('hide');
    $('whoami').textContent = '管理员：' + state.user;
    boot();
  }

  function clearAuth() {
    state.token = ''; state.user = ''; state.uid = '';
    localStorage.removeItem(K.token);
    localStorage.removeItem(K.user);
    localStorage.removeItem(K.uid);
  }

  function doLogin() {
    var u = $('gUser').value.trim();
    var p = $('gPass').value;
    $('gateErr').textContent = '';
    if (!u || !p) { $('gateErr').textContent = '请输入账号和密码'; return; }
    var btn = $('btnGateLogin');
    btn.disabled = true;
    api('POST', '/api/user/login', new URLSearchParams({ username: u, password: p })).then(function (r) {
      btn.disabled = false;
      if (r.status === 200 && r.data && r.data.token) {
        if (r.data.role === 'ADMIN') {
          setAuth(r.data);
          toast('登录成功', 'ok');
        } else {
          clearAuth();
          showGate('请使用管理员账号登录');
        }
      } else if (r.status === 401) {
        $('gateErr').textContent = '账号或密码不正确';
      } else {
        $('gateErr').textContent = errText(r, '登录失败');
      }
    });
  }

  // ---------------- 通用表单弹窗 ----------------
  /*
   * opts = {
   *   title, sub, wide,
   *   fields: [{key,label,type,value,placeholder,disabled,options:[{v,t}]}],
   *   submitText,
   *   onSubmit(values, done)   // 调 done(false) 保持弹窗打开
   * }
   */
  function openForm(opts) {
    var html = '<h3>' + esc(opts.title) + '</h3>' +
      (opts.sub ? '<div class="sub">' + esc(opts.sub) + '</div>' : '') +
      '<div' + (opts.wide ? ' class="form-grid"' : '') + '>';

    opts.fields.forEach(function (f) {
      // full=true 的字段（长文本、下拉等）横跨两列
      html += '<div class="field' + (f.full ? ' full' : '') + '"><label>' + esc(f.label) + '</label>';
      if (f.type === 'select') {
        html += '<select id="fld-' + f.key + '">';
        f.options.forEach(function (o) {
          html += '<option value="' + esc(o.v) + '"' + (String(f.value) === String(o.v) ? ' selected' : '') + '>' + esc(o.t) + '</option>';
        });
        html += '</select>';
      } else if (f.type === 'textarea') {
        html += '<textarea id="fld-' + f.key + '" rows="' + (f.rows || 4) + '"' +
          (f.placeholder ? ' placeholder="' + esc(f.placeholder) + '"' : '') + '>' +
          (f.value === undefined || f.value === null ? '' : esc(f.value)) + '</textarea>';
      } else {
        html += '<input id="fld-' + f.key + '" type="' + (f.type || 'text') + '"' +
          ' value="' + esc(f.value === undefined || f.value === null ? '' : f.value) + '"' +
          (f.placeholder ? ' placeholder="' + esc(f.placeholder) + '"' : '') +
          (f.disabled ? ' disabled' : '') + '>';
      }
      html += '</div>';
    });

    html += '</div>';   // 关闭 form-grid（窄表单时 gridCls 为空，多一个空 div 无害）

    html += '<div class="err" id="formErr"></div>' +
      '<div class="actions">' +
      '<button class="btn" id="btnFormCancel">取消</button>' +
      '<button class="btn primary" id="btnFormSubmit">' + esc(opts.submitText || '保存') + '</button>' +
      '</div>';

    var sheet = $('formSheet');
    sheet.className = 'sheet' + (opts.wide ? ' wide' : '');
    sheet.innerHTML = html;
    $('formErr').textContent = '';
    $('formModal').classList.add('show');

    $('btnFormCancel').addEventListener('click', closeForm);
    $('btnFormSubmit').addEventListener('click', function () {
      var values = {};
      var missing = null;
      opts.fields.forEach(function (f) {
        var el = $('fld-' + f.key);
        values[f.key] = el.value;
      });
      var btn = $('btnFormSubmit');
      btn.disabled = true;
      Promise.resolve(opts.onSubmit(values, function (keepOpen, msg) {
        btn.disabled = false;
        if (keepOpen) $('formErr').textContent = msg || '';
        else closeForm();
      }));
    });

    var first = opts.fields[0] && $('fld-' + opts.fields[0].key);
    if (first && !first.disabled) first.focus();
  }

  function closeForm() {
    $('formModal').classList.remove('show');
    $('formSheet').innerHTML = '';
  }

  // ---------------- 分页工具 ----------------
  function pagerHtml(prefix, page, size, total) {
    var pages = Math.max(1, Math.ceil(total / size));
    return '<span>共 ' + total + ' 条</span>' +
      '<button class="btn" id="btn-' + prefix + '-prev"' + (page <= 1 ? ' disabled' : '') + '>上一页</button>' +
      '<span>' + page + ' / ' + pages + '</span>' +
      '<button class="btn" id="btn-' + prefix + '-next"' + (page >= pages ? ' disabled' : '') + '>下一页</button>';
  }

  // ================= 概览 =================
  function initOverview() {
    api('GET', '/api/user/list?page=1&size=1').then(function (r) {
      $('st-users').textContent = (r.status === 200 && r.data) ? r.data.total : '—';
    });
    api('GET', '/api/catalog/list?page=1&size=1').then(function (r) {
      $('st-dishes').textContent = (r.status === 200 && r.data) ? r.data.total : '—';
    });
    api('GET', '/api/order/admin/list?page=1&size=1&status=2').then(function (r) {
      $('st-pending').textContent = (r.status === 200 && r.data) ? r.data.total : '—';
    });

    var tb = $('ov-orders');
    api('GET', '/api/order/admin/list?page=1&size=6').then(function (r) {
      $('st-orders').textContent = (r.status === 200 && r.data) ? r.data.total : '—';
      if (r.status !== 200 || !r.data) {
        tb.innerHTML = '<tr><td colspan="6" class="empty-row">订单服务不可用</td></tr>';
        return;
      }
      var rows = r.data.records || [];
      if (!rows.length) { tb.innerHTML = '<tr><td colspan="6" class="empty-row">暂无订单</td></tr>'; return; }
      tb.innerHTML = rows.map(function (o) {
        return '<tr><td class="mono">' + esc(o.id) + '</td><td class="mono">' + esc(o.number) + '</td>' +
          '<td class="mono">' + esc(o.userId) + '</td><td class="mono">' + esc(o.amount) + '</td>' +
          '<td>' + statusBadge(o.status) + '</td><td class="mono">' + esc(fmtTime(o.orderTime)) + '</td></tr>';
      }).join('');
    });

    var datePicker = $('appointmentDate');
    var refreshAppointments = $('btnRefreshAppointments');
    datePicker.value = datePicker.value || isoToday();
    datePicker.onchange = refreshAppointments.onclick = function () {
      if (!datePicker.value) datePicker.value = isoToday();
      if (datePicker.reportValidity()) loadAppointments(datePicker.value);
    };
    loadAppointments(datePicker.value);

    loadStats();
  }

  function isoToday() {
    var d = new Date();
    var month = String(d.getMonth() + 1).padStart(2, '0');
    var day = String(d.getDate()).padStart(2, '0');
    return d.getFullYear() + '-' + month + '-' + day;
  }

  function appointmentBadge(status, text) {
    var cls = status === 1 ? 'warn' : ((status === 6 || status === 7) ? 'err' : 'ok');
    return '<span class="badge ' + cls + '">' + esc(text || STATUS[status] || '未知') + '</span>';
  }

  var appointmentRequest = 0;
  function loadAppointments(date) {
    var list = $('appointmentList');
    var summary = $('appointmentSummary');
    if (!list || !summary) return;
    var request = ++appointmentRequest;
    list.setAttribute('aria-busy', 'true');
    summary.textContent = '正在加载预约…';
    list.innerHTML = '<div class="empty-state">正在加载预约…</div>';

    api('GET', '/api/order/admin/appointments?date=' + encodeURIComponent(date)).then(function (r) {
      if (request !== appointmentRequest) return;
      list.setAttribute('aria-busy', 'false');
      if (r.status !== 200 || !r.data) {
        summary.innerHTML = '<span class="summary-number">—</span><span>暂时无法读取预约</span>';
        list.innerHTML = '<div class="empty-state">预约服务暂不可用，请刷新重试。</div>';
        return;
      }
      var records = r.data.records || [];
      summary.innerHTML = '<span class="summary-number">' + esc(r.data.total || 0) +
        '</span><span>个预约安排</span>';
      if (!records.length) {
        list.innerHTML = '<div class="empty-state">这一天还没有预约安排。</div>';
        return;
      }
      list.innerHTML = records.map(function (item) {
        var appointment = fmtTime(item.appointmentTime);
        var time = appointment.length >= 16 ? appointment.slice(11, 16) : '待定';
        var title = item.serviceName || '宠物洗护服务';
        var customer = item.contactName || ('用户 #' + (item.userId || '—'));
        var mode = item.serviceMode || (String(item.serviceType) === '1' ? '上门服务' : '到店服务');
        return '<div class="appointment-row">' +
          '<div class="appointment-time">' + esc(time) + '</div>' +
          '<div class="appointment-main"><b>' + esc(title) + '</b><span>' + esc(customer + ' · ' + mode) + '</span></div>' +
          appointmentBadge(Number(item.status), item.statusText) +
          '</div>';
      }).join('');
    });
  }

  // ================= 概览图表 =================
  //
  // 不用 Chart.js 之类的库：这个项目前端刻意零外部依赖（离线也要能跑），
  // 而且这两张图形态固定，手写 SVG 反而更可控（不用应付 CDN 失败、版本差异）。
  var CHART_COLORS = '#e56b45';
  var CHART_ACCENT = '#2a9d8f';

  var STATUS_DEFS = [
    { key: '1', name: '待付款', color: '#f5a623' },
    { key: '2', name: '待服务', color: '#e56b45' },
    { key: '3', name: '服务中', color: '#2a9d8f' },
    { key: '4', name: '待确认', color: '#6d7f72' },
    { key: '5', name: '服务已完成', color: '#4b9b63' },
    { key: '6', name: '已取消', color: '#8a94a6' },
    { key: '7', name: '已退款', color: '#a45f54' }
  ];

  function loadStats() {
    api('GET', '/api/order/stats').then(function (r) {
      if (r.status !== 200 || !r.data) {
        $('chartTrend').innerHTML = '<div class="chart-empty">统计数据加载失败（订单服务不可用）</div>';
        $('chartStatus').innerHTML = '<div class="chart-empty">统计数据加载失败</div>';
        return;
      }
      drawTrend(r.data.daily || []);
      drawStatus(r.data.statusCounts || {});
    });
  }

  /** 近 7 天：柱状为下单量，折线为当日收款减退款。 */
  function drawTrend(daily) {
    var host = $('chartTrend');
    if (!host) return;
    if (!daily.length) { host.innerHTML = '<div class="chart-empty">暂无数据</div>'; return; }

    var W = 640, H = 232, padL = 42, padR = 18, padT = 20, padB = 34;
    var iw = W - padL - padR, ih = H - padT - padB;

    var counts = [], revs = [], maxC = 0, minR = 0, maxR = 0;
    for (var i = 0; i < daily.length; i++) {
      var c = Number(daily[i].orders) || 0;
      var v = Number(daily[i].revenue) || 0;
      counts.push(c); revs.push(v);
      if (c > maxC) maxC = c;
      if (v < minR) minR = v;
      if (v > maxR) maxR = v;
    }
    var hasRev = maxR !== minR;
    if (maxC === 0 && !hasRev) {
      host.innerHTML = '<div class="chart-empty">近 7 天暂无营业记录</div>';
      return;
    }
    maxC = Math.max(4, Math.ceil(maxC / 4) * 4);

    var step = iw / daily.length;
    var barW = Math.min(36, step * 0.46);

    var svg = '<svg viewBox="0 0 ' + W + ' ' + H + '" preserveAspectRatio="xMidYMid meet" role="img" aria-label="近 7 天订单趋势">';

    // y 轴网格（按订单量刻度）
    for (var g = 0; g <= 4; g++) {
      var gy = padT + ih - (ih * g / 4);
      svg += '<line x1="' + padL + '" y1="' + gy + '" x2="' + (W - padR) + '" y2="' + gy +
             '" stroke="#eef1f6" stroke-width="1"/>';
      svg += '<text x="' + (padL - 8) + '" y="' + (gy + 3.5) + '" text-anchor="end" font-size="10" fill="#8a94a6">' +
             Math.round(maxC * g / 4) + '</text>';
    }

    var pts = [];
    for (var j = 0; j < daily.length; j++) {
      var cx = padL + step * j + step / 2;
      var bh = ih * counts[j] / maxC;
      var by = padT + ih - bh;

      if (counts[j] > 0) {
        svg += '<rect x="' + (cx - barW / 2) + '" y="' + by + '" width="' + barW + '" height="' +
               Math.max(bh, 2) + '" rx="4" fill="' + CHART_COLORS + '" opacity="0.85"/>';
        svg += '<text x="' + cx + '" y="' + (by - 6) + '" text-anchor="middle" font-size="10.5" ' +
               'font-weight="600" fill="' + CHART_COLORS + '">' + counts[j] + '</text>';
      }

      svg += '<text x="' + cx + '" y="' + (H - 12) + '" text-anchor="middle" font-size="10.5" fill="#8a94a6">' +
             esc(String(daily[j].day).slice(5)) + '</text>';

      if (hasRev) pts.push([cx, padT + ih * (maxR - revs[j]) / (maxR - minR)]);
    }

    // 营收折线：全为 0 时不画，避免一条贴底的假趋势
    if (hasRev) {
      var zeroY = padT + ih * maxR / (maxR - minR);
      svg += '<line x1="' + padL + '" y1="' + zeroY + '" x2="' + (W - padR) + '" y2="' + zeroY +
             '" stroke="' + CHART_ACCENT + '" stroke-opacity="0.35" stroke-dasharray="4 4"/>';
      var d = '';
      for (var k = 0; k < pts.length; k++) {
        d += (k === 0 ? 'M' : ' L') + pts[k][0].toFixed(1) + ' ' + pts[k][1].toFixed(1);
      }
      svg += '<path d="' + d + '" fill="none" stroke="' + CHART_ACCENT +
             '" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"/>';
      for (var m = 0; m < pts.length; m++) {
        svg += '<circle cx="' + pts[m][0].toFixed(1) + '" cy="' + pts[m][1].toFixed(1) +
               '" r="3.2" fill="#fff" stroke="' + CHART_ACCENT + '" stroke-width="2"><title>' +
               esc(daily[m].day) + ' 净收款 ¥' + revs[m].toFixed(2) + '</title></circle>';
      }
    }
    svg += '</svg>';

    host.innerHTML =
      '<div class="chart-legend-row">' +
      '  <span><i style="background:' + CHART_COLORS + '"></i>订单量（单）</span>' +
      (hasRev ? '  <span><i style="background:' + CHART_ACCENT + '"></i>模拟净收款（元）</span>' : '') +
      '</div>' + svg;
  }

  /** 订单状态分布：环形图 + 图例 */
  function drawStatus(counts) {
    var host = $('chartStatus');
    if (!host) return;

    var items = [], total = 0;
    for (var i = 0; i < STATUS_DEFS.length; i++) {
      var v = Number(counts[STATUS_DEFS[i].key]) || 0;
      total += v;
      items.push({ name: STATUS_DEFS[i].name, color: STATUS_DEFS[i].color, v: v });
    }
    if (!total) { host.innerHTML = '<div class="chart-empty">暂无订单数据</div>'; return; }

    var size = 180, r = 66, sw = 26;
    var cx = size / 2, cy = size / 2;
    var circ = 2 * Math.PI * r;
    var acc = 0;

    var svg = '<svg viewBox="0 0 ' + size + ' ' + size + '" width="180" height="180" role="img" aria-label="订单状态分布">';
    svg += '<circle cx="' + cx + '" cy="' + cy + '" r="' + r + '" fill="none" stroke="#f1f3f7" stroke-width="' + sw + '"/>';

    for (var j = 0; j < items.length; j++) {
      if (items[j].v <= 0) continue;
      var len = circ * items[j].v / total;
      // 每段留 1.5px 缝隙，分段之间才有分隔感
      var gap = Math.min(1.5, len / 4);
      svg += '<circle cx="' + cx + '" cy="' + cy + '" r="' + r + '" fill="none" stroke="' + items[j].color +
             '" stroke-width="' + sw + '" stroke-dasharray="' + Math.max(len - gap, 0.5) + ' ' + (circ - Math.max(len - gap, 0.5)) +
             '" stroke-dashoffset="' + (-acc) + '" transform="rotate(-90 ' + cx + ' ' + cy + ')"/>';
      acc += len;
    }

    svg += '<text x="' + cx + '" y="' + (cy + 2) + '" text-anchor="middle" font-size="24" font-weight="700" fill="#1b2130">' +
           total + '</text>';
    svg += '<text x="' + cx + '" y="' + (cy + 20) + '" text-anchor="middle" font-size="11" fill="#8a94a6">总订单</text>';
    svg += '</svg>';

    var legend = items.map(function (it) {
      var pct = total ? (it.v * 100 / total) : 0;
      return '<div class="legend-item">' +
        '<span class="legend-dot" style="background:' + it.color + '"></span>' +
        '<span class="legend-name">' + it.name + '</span>' +
        '<span class="legend-val">' + it.v + ' · ' + pct.toFixed(1) + '%</span>' +
        '</div>';
    }).join('');

    host.innerHTML = '<div class="chart-split">' + svg + '<div class="chart-legend">' + legend + '</div></div>';
  }

  // ================= 用户 =================
  var uS = { page: 1, size: 10, total: 0 };

  function initUsers() {
    $('btn-u-search').addEventListener('click', function () { loadUsers(1); });
    $('u-keyword').addEventListener('keydown', function (e) { if (e.key === 'Enter') loadUsers(1); });
    $('btn-u-new').addEventListener('click', function () { editUser(null); });
    $('u-tbody').addEventListener('click', function (e) {
      var b = e.target.closest('button[data-act]');
      if (!b) return;
      var id = b.getAttribute('data-id');
      if (b.getAttribute('data-act') === 'edit') editUser(id);
      else delUser(id, b.getAttribute('data-name'));
    });
    loadUsers(1);
  }

  function loadUsers(page) {
    uS.page = page || uS.page;
    var kw = $('u-keyword').value.trim();
    var path = '/api/user/list?page=' + uS.page + '&size=' + uS.size + (kw ? '&keyword=' + encodeURIComponent(kw) : '');
    var tb = $('u-tbody');
    api('GET', path).then(function (r) {
      if (r.status !== 200 || !r.data) {
        tb.innerHTML = '<tr><td colspan="6" class="empty-row">加载失败：' + esc(errText(r)) + '</td></tr>';
        return;
      }
      uS.total = r.data.total || 0;
      var rows = r.data.records || [];
      tb.innerHTML = rows.length ? rows.map(function (u) {
        return '<tr><td class="mono">' + esc(u.id) + '</td><td>' + esc(u.username) + '</td>' +
          '<td>' + esc(u.name) + '</td><td class="mono">' + esc(u.phone) + '</td>' +
          '<td class="hint" style="max-width:200px;overflow:hidden;text-overflow:ellipsis">' + esc(u.avatar) + '</td>' +
          '<td><button class="linkbtn" data-act="edit" data-id="' + esc(u.id) + '">编辑</button>' +
          '<button class="linkbtn danger" data-act="del" data-id="' + esc(u.id) + '" data-name="' + esc(u.username) + '">删除</button></td></tr>';
      }).join('') : '<tr><td colspan="6" class="empty-row">没有匹配的用户</td></tr>';
      $('u-pager').innerHTML = pagerHtml('u', uS.page, uS.size, uS.total);
      $('btn-u-prev').addEventListener('click', function () { loadUsers(uS.page - 1); });
      $('btn-u-next').addEventListener('click', function () { loadUsers(uS.page + 1); });
    });
  }

  function editUser(id) {
    var isEdit = !!id;
    var p = isEdit
      ? api('GET', '/api/user/' + id).then(function (r) { return r.status === 200 ? r.data : {}; })
      : Promise.resolve({});

    p.then(function (u) {
      openForm({
        title: isEdit ? '编辑用户 #' + id : '新增用户',
        sub: isEdit ? '密码留空表示不修改' : '密码会在服务端用 BCrypt 加密存储',
        fields: [
          { key: 'username', label: '用户名', value: u.username, disabled: isEdit, placeholder: '3~20 位字母、数字或下划线' },
          { key: 'password', label: '密码', type: 'password', value: '', placeholder: isEdit ? '留空表示不改' : '6~32 位' },
          { key: 'name', label: '姓名', value: u.name },
          { key: 'phone', label: '手机号', value: u.phone, placeholder: '11 位、1 开头' },
          { key: 'sex', label: '性别', type: 'select', value: '', options: [{ v: '', t: '未设置' }, { v: '1', t: '男' }, { v: '0', t: '女' }] }
        ],
        submitText: '保存',
        onSubmit: function (v, done) {
          var body = { name: v.name.trim(), phone: v.phone.trim(), sex: v.sex, password: v.password };
          if (!body.name) { done(true, '姓名不能为空'); return; }
          if (!body.phone) delete body.phone;
          if (!body.sex) delete body.sex;
          if (!body.password) delete body.password;

          var req;
          if (isEdit) {
            req = api('PUT', '/api/user/' + id, body);
          } else {
            if (!v.username.trim()) { done(true, '用户名不能为空'); return; }
            if (!v.password) { done(true, '新增时密码不能为空'); return; }
            body.username = v.username.trim();
            req = api('POST', '/api/user', body);
          }
          req.then(function (r) {
            if (r.status === 200) { done(false); toast(isEdit ? '已保存' : '已新增', 'ok'); loadUsers(); }
            else done(true, errText(r));
          });
        }
      });
    });
  }

  function delUser(id, name) {
    if (!confirm('确定删除用户「' + name + '」(id=' + id + ')？')) return;
    api('DELETE', '/api/user/' + id).then(function (r) {
      if (r.status === 200) { toast('已删除', 'ok'); loadUsers(); }
      else toast(errText(r), 'err');
    });
  }

  // ================= 服务项目 =================
  var dS = { page: 1, size: 10, total: 0 };

  function initServices() {
    $('btn-d-search').addEventListener('click', function () { loadDishes(1); });
    $('d-keyword').addEventListener('keydown', function (e) { if (e.key === 'Enter') loadDishes(1); });
    $('btn-d-new').addEventListener('click', function () { editDish(null); });
    $('d-tbody').addEventListener('click', function (e) {
      var b = e.target.closest('button[data-act]');
      if (!b) return;
      var id = b.getAttribute('data-id');
      var act = b.getAttribute('data-act');
      if (act === 'edit') editDish(id);
      else if (act === 'toggle') toggleDish(id, b.getAttribute('data-status'));
      else if (act === 'stock') doReplenish(id, b.getAttribute('data-name'));
      else delDish(id, b.getAttribute('data-name'));
    });
    loadDishes(1);
  }

  function loadDishes(page) {
    dS.page = page || dS.page;
    var kw = $('d-keyword').value.trim();
    var path = '/api/catalog/list?page=' + dS.page + '&size=' + dS.size + (kw ? '&keyword=' + encodeURIComponent(kw) : '');
    var tb = $('d-tbody');
    api('GET', path).then(function (r) {
      if (r.status !== 200 || !r.data) {
        tb.innerHTML = '<tr><td colspan="6" class="empty-row">加载失败：' + esc(errText(r)) + '</td></tr>';
        return;
      }
      dS.total = r.data.total || 0;
      var rows = r.data.records || [];
      // 先渲染列表，库存列留占位；批量查完再回填，避免页面等 N 次请求
      tb.innerHTML = rows.length ? rows.map(function (d) {
        var on = d.status === 'ON_SALE';
        return '<tr><td class="mono">' + esc(d.id) + '</td><td>' + esc(d.name) + '</td>' +
          '<td class="mono">' + esc(d.price) + '</td><td class="mono">' + esc(d.durationMinutes) + '</td>' +
          '<td class="mono" data-stock="' + esc(d.id) + '">…</td>' +
          '<td><span class="badge ' + (on ? 'ok' : 'off') + '">' + (on ? '上架' : '下架') + '</span></td>' +
          '<td><button class="linkbtn" data-act="stock" data-id="' + esc(d.id) +
            '" data-name="' + esc(d.name) + '">补货</button>' +
          '<button class="linkbtn" data-act="edit" data-id="' + esc(d.id) + '">编辑</button>' +
          '<button class="linkbtn" data-act="toggle" data-id="' + esc(d.id) + '" data-status="' + esc(d.status) + '">' +
          (on ? '下架' : '上架') + '</button>' +
          '<button class="linkbtn danger" data-act="del" data-id="' + esc(d.id) + '" data-name="' + esc(d.name) + '">删除</button></td></tr>';
      }).join('') : '<tr><td colspan="7" class="empty-row">没有匹配的项目</td></tr>';

      if (rows.length) loadStocks(rows);
      $('d-pager').innerHTML = pagerHtml('d', dS.page, dS.size, dS.total);
      $('btn-d-prev').addEventListener('click', function () { loadDishes(dS.page - 1); });
      $('btn-d-next').addEventListener('click', function () { loadDishes(dS.page + 1); });
    });
  }

  /**
   * 批量拉库存并回填到各行。
   * 一次请求拿整页库存，而不是每行发一次。
   */
  function loadStocks(rows) {
    var ids = rows.map(function (d) { return d.id; }).join(',');
    api('POST', '/api/inventory/query-batch?dishIds=' + encodeURIComponent(ids)).then(function (r) {
      var stocks = (r.status === 200 && r.data && r.data.stocks) ? r.data.stocks : {};
      Array.prototype.forEach.call(document.querySelectorAll('[data-stock]'), function (td) {
        var id = td.getAttribute('data-stock');
        var qty = stocks[id];
        if (qty === undefined || qty === null) {
          td.innerHTML = '<span style="color:#9aa3b2">无库存记录</span>';
          return;
        }
        var n = Number(qty);
        td.innerHTML = n > 0
          ? '<b style="color:#12915b">' + n + '</b>'
          : '<b style="color:#c62828">0</b> <span class="badge err">已售罄</span>';
      });
    });
  }

  /** 补货弹窗 */
  function doReplenish(id, name) {
    openForm({
      title: '补货 · ' + name,
      sub: '给该服务项目增加可预约名额，会均分到各个库存桶',
      fields: [{
        key: 'count', label: '补货数量', type: 'number',
        placeholder: '如 50'
      }],
      submitText: '确认补货',
      onSubmit: function (v, done) {
        var n = Number(v.count);
        if (!v.count || !isFinite(n) || n <= 0) { done(true, '请输入大于 0 的数量'); return; }

        api('POST', '/api/inventory/replenish?dishId=' + encodeURIComponent(id) +
            '&count=' + n).then(function (r) {
          if (r.status === 200 && r.data && r.data.success) {
            done(false);
            toast('已补货 ' + r.data.replenished + ' 件，当前剩余 ' + r.data.remaining, 'ok');
            loadDishes(dS.page);
          } else {
            done(true, errText(r, '补货失败'));
          }
        });
      }
    });
  }

  function editDish(id) {
    var isEdit = !!id;
    var p = isEdit
      ? api('GET', '/api/catalog/' + id).then(function (r) { return r.status === 200 ? r.data : {}; })
      : Promise.resolve({ status: 'ON_SALE' });

    p.then(function (d) {
      openForm({
        title: isEdit ? '编辑服务项目 #' + id : '新增服务项目',
        sub: '保存后该项目的详情缓存会立即失效',
        fields: [
          { key: 'name', label: '名称', value: d.name, placeholder: '如：宠物药浴' },
          { key: 'subtitle', label: '副标题', value: d.subtitle, placeholder: '卡片上的一句话卖点，如「深层清洁 · 舒缓皮肤」' },
          { key: 'price', label: '价格（元）', type: 'number', value: d.price, placeholder: '必须大于 0' },
          { key: 'durationMinutes', label: '时长（分钟）', type: 'number', value: d.durationMinutes, placeholder: '1~1440' },
          { key: 'suitFor', label: '适用宠物', value: d.suitFor, placeholder: '如：小型犬 / 短毛猫' },
          { key: 'includes', label: '服务包含', value: d.includes, placeholder: '用竖线分隔：基础清洁|吹干|修甲|耳道护理' },
          { key: 'notice', label: '预约须知', value: d.notice, placeholder: '如：请提前 2 小时预约' },
          { key: 'description', label: '详细介绍', type: 'textarea', rows: 5, value: d.description, placeholder: '多段说明，详情页会原样展示' },
          { key: 'status', label: '状态', type: 'select', value: d.status || 'ON_SALE', options: [{ v: 'ON_SALE', t: '上架' }, { v: 'OFF_SHELF', t: '下架' }] }
        ],
        submitText: '保存',
        onSubmit: function (v, done) {
          var body = {
            name: v.name.trim(),
            subtitle: v.subtitle.trim(),
            price: v.price === '' ? null : Number(v.price),
            durationMinutes: v.durationMinutes === '' ? null : Number(v.durationMinutes),
            suitFor: v.suitFor.trim(),
            includes: v.includes.trim(),
            notice: v.notice.trim(),
            description: v.description.trim(),
            status: v.status
          };
          if (!body.name) { done(true, '名称不能为空'); return; }
          if (body.price === null) { done(true, '价格不能为空'); return; }
          if (body.durationMinutes === null) { done(true, '时长不能为空'); return; }

          var req = isEdit ? api('PUT', '/api/catalog/' + id, body) : api('POST', '/api/catalog', body);
          req.then(function (r) {
            if (r.status === 200) { done(false); toast(isEdit ? '已保存' : '已新增', 'ok'); loadDishes(); }
            else done(true, errText(r));
          });
        }
      });
    });
  }

  function toggleDish(id, status) {
    var next = status === 'ON_SALE' ? 'OFF_SHELF' : 'ON_SALE';
    api('PUT', '/api/catalog/' + id, { status: next }).then(function (r) {
      if (r.status === 200) { toast(next === 'ON_SALE' ? '已上架' : '已下架', 'ok'); loadDishes(); }
      else toast(errText(r), 'err');
    });
  }

  function delDish(id, name) {
    if (!confirm('确定删除项目「' + name + '」？\n如果已有历史订单，建议改为下架。')) return;
    api('DELETE', '/api/catalog/' + id).then(function (r) {
      if (r.status === 200) { toast('已删除', 'ok'); loadDishes(); }
      else toast(errText(r), 'err');
    });
  }

  // ================= 订单 =================
  var oS = { page: 1, size: 10, total: 0 };
  var STATUS = { 1: '待付款', 2: '待服务', 3: '服务中', 4: '待确认', 5: '服务已完成', 6: '已取消', 7: '已退款' };

  function statusBadge(s) {
    var cls = s === 1 ? 'warn' : ((s === 6 || s === 7) ? 'err' : 'ok');
    return '<span class="badge ' + cls + '">' + esc(s) + ' ' + (STATUS[s] || '未知') + '</span>';
  }
  function fmtTime(t) { return t ? String(t).replace('T', ' ') : ''; }

  function initOrders() {
    $('btn-o-search').addEventListener('click', function () { loadOrders(1); });
    $('o-user').addEventListener('keydown', function (e) { if (e.key === 'Enter') loadOrders(1); });
    $('btn-o-reset').addEventListener('click', function () {
      $('o-user').value = ''; $('o-status').value = ''; loadOrders(1);
    });
    $('o-tbody').addEventListener('click', function (e) {
      var adv = e.target.closest('button[data-adv]');
      if (adv) { doAdvance(adv); return; }
      var b = e.target.closest('button[data-order]');
      if (b) showOrder(b.getAttribute('data-order'));
    });
    loadOrders(1);
  }

  /**
   * 按订单当前状态给出可执行的操作按钮。
   *
   * 按钮是「按状态」生成的，不是固定几个 —— 已完成的订单不该显示「接单」。
   * 但这只是界面层的过滤，真正的拦截在服务端：advanceStatus 的 WHERE 带 status 条件，
   * 并发下别人先改了状态，这里的按钮就会失效并返回 409。
   */
  /** 管理端列表里的预约摘要：上门/到店 + 时间 */
  function bookBrief(o) {
    if (!o.appointmentTime) return '<span style="color:#9aa3b2">—</span>';
    var type = Number(o.serviceType) === 2 ? '到店' : '上门';
    var when = String(o.appointmentTime).replace('T', ' ').slice(5, 16);
    return type + '<br>' + when;
  }

  function orderActions(o) {
    var acts = {
      1: [['cancel', '取消']],
      2: [['start', '开始服务'], ['cancel', '取消并模拟退款']],
      3: [['service-complete', '完成服务']],
      4: [['complete', '完成服务']],
      5: [],
      6: []
    }[Number(o.status)] || [];

    return acts.map(function (a) {
      return '<button class="linkbtn' + (a[0] === 'cancel' ? ' danger' : '') +
        '" data-adv="' + esc(o.id) + '" data-act="' + a[0] + '">' + a[1] + '</button>';
    }).join('');
  }

  function loadOrders(page) {
    oS.page = page || oS.page;
    var uid = $('o-user').value.trim();
    var st = $('o-status').value;
    var path = '/api/order/admin/list?page=' + oS.page + '&size=' + oS.size +
      (uid ? '&userId=' + encodeURIComponent(uid) : '') + (st ? '&status=' + encodeURIComponent(st) : '');
    var tb = $('o-tbody');
    api('GET', path).then(function (r) {
      if (r.status !== 200 || !r.data) {
        tb.innerHTML = '<tr><td colspan="8" class="empty-row">加载失败：' + esc(errText(r)) + '</td></tr>';
        $('o-pager').innerHTML = '';
        return;
      }
      oS.total = r.data.total || 0;
      var rows = r.data.records || [];
      tb.innerHTML = rows.length ? rows.map(function (o) {
        return '<tr><td class="mono">' + esc(o.id) + '</td><td class="mono">' + esc(o.number) + '</td>' +
          '<td class="mono">' + esc(o.userId) + '</td><td class="mono">' + esc(o.amount) + '</td>' +
          '<td>' + statusBadge(o.status) + '</td><td class="mono">' + esc(fmtTime(o.orderTime)) + '</td>' +
          '<td class="mono" style="font-size:12px">' + bookBrief(o) + '</td>' +
          '<td class="nowrap">' + orderActions(o) +
          '<button class="linkbtn" data-order="' + esc(o.id) + '">详情</button></td></tr>';
      }).join('') : '<tr><td colspan="8" class="empty-row">没有匹配的订单</td></tr>';
      $('o-pager').innerHTML = pagerHtml('o', oS.page, oS.size, oS.total);
      $('btn-o-prev').addEventListener('click', function () { loadOrders(oS.page - 1); });
      $('btn-o-next').addEventListener('click', function () { loadOrders(oS.page + 1); });
    });
  }

  var ADV_TEXT = { start: '开始服务', 'service-complete': '完成服务', complete: '完成服务', cancel: '取消' };

  function doAdvance(btn) {
    var id = btn.getAttribute('data-adv');
    var act = btn.getAttribute('data-act');
    var label = btn.textContent.trim() || ADV_TEXT[act] || act;

    // 取消是不可逆操作，必须确认；其余是推进操作，直接执行
    if (act === 'cancel' && !confirm('确定要' + label + '订单 #' + id + ' 吗？')) return;

    btn.disabled = true;
    api('POST', '/api/order/admin/' + encodeURIComponent(id) + '/advance?action=' + encodeURIComponent(act))
      .then(function (r) {
        btn.disabled = false;
        if (r.status === 200) {
          toast('已' + label, 'ok');
          loadOrders(oS.page);
        } else {
          toast(errText(r), 'err');
          // 状态可能已经变了，刷新让按钮跟着更新
          loadOrders(oS.page);
        }
      });
  }

  function showOrder(id) {
    api('GET', '/api/order/admin/' + id).then(function (r) {
      if (r.status !== 200) { toast(errText(r), 'err'); return; }
      var o = r.data;
      var details = o.details || [];
      var html = '<h3>订单详情</h3><div class="sub">' + esc(o.number) + '</div>';
      html += '<div class="field"><label>状态</label><div>' + statusBadge(o.status) + '</div></div>';
      html += '<div class="field"><label>用户 / 金额</label><div class="mono">userId=' + esc(o.userId) + '　¥' + esc(o.amount) + '</div></div>';
      html += '<div class="field"><label>下单时间</label><div class="mono">' + esc(fmtTime(o.orderTime)) + '</div></div>';
      if (o.cancelReason) html += '<div class="field"><label>取消原因</label><div>' + esc(o.cancelReason) + '</div></div>';
      html += '<div class="field"><label>明细</label>';
      html += details.length
        ? details.map(function (d) {
            return '<div class="mono" style="padding:5px 0;border-bottom:1px dashed #eef1f6">' +
              esc(d.name) + '　×' + esc(d.number) + '　¥' + esc(d.amount) + '</div>';
          }).join('')
        : '<div class="hint">无明细</div>';
      html += '</div><div class="actions"><button class="btn" id="btnOrderClose">关闭</button></div>';

      $('formSheet').className = 'sheet';
      $('formSheet').innerHTML = html;
      $('formModal').classList.add('show');
      $('btnOrderClose').addEventListener('click', closeForm);
    });
  }

  // ================= 优惠券 =================
  var cS = { page: 1, size: 10, total: 0, rows: [] };

  function initCoupons() {
    $('btn-c-search').addEventListener('click', function () { loadCoupons(1); });
    $('c-keyword').addEventListener('keydown', function (e) { if (e.key === 'Enter') loadCoupons(1); });
    $('btn-c-new').addEventListener('click', function () { editCoupon(null); });
    $('btn-c-refresh').addEventListener('click', loadCouponStock);

    $('c-tbody').addEventListener('click', function (e) {
      var b = e.target.closest('button[data-act]');
      if (!b) return;
      var id = b.getAttribute('data-id');
      var act = b.getAttribute('data-act');
      if (act === 'edit') editCoupon(id);
      else if (act === 'del') delCoupon(id, b.getAttribute('data-title'));
      else if (act === 'preheat') preheatCoupon(id);
      else if (act === 'reset') resetCoupon(id);
    });

    loadCoupons(1);
    loadCouponStock();
  }

  function loadCoupons(page) {
    cS.page = page || cS.page;
    var kw = $('c-keyword').value.trim();
    var path = '/api/seckill/coupon/list?page=' + cS.page + '&size=' + cS.size +
      (kw ? '&keyword=' + encodeURIComponent(kw) : '');
    var tb = $('c-tbody');
    api('GET', path).then(function (r) {
      if (r.status !== 200 || !r.data) {
        tb.innerHTML = '<tr><td colspan="8" class="empty-row">加载失败：' + esc(errText(r)) + '</td></tr>';
        $('c-pager').innerHTML = '';
        return;
      }
      cS.total = r.data.total || 0;
      cS.rows = r.data.records || [];
      tb.innerHTML = cS.rows.length ? cS.rows.map(function (c) {
        var on = c.status === 1;
        return '<tr><td class="mono">' + esc(c.id) + '</td>' +
          '<td>' + esc(c.title) + '</td>' +
          '<td class="mono">¥' + esc(c.discountAmount) + '</td>' +
          '<td class="mono">满 ' + esc(c.threshold) + '</td>' +
          '<td class="mono">' + (Number(c.price) > 0 ? '¥' + esc(c.price) : '免费') + '</td>' +
          '<td class="mono">' + esc(c.totalStock) + '</td>' +
          '<td class="mono" style="font-size:12px">' + esc(fmtTime(c.startTime)) + '<br>' +
            esc(fmtTime(c.endTime)) + '</td>' +
          '<td><span class="badge ' + (on ? 'ok' : 'off') + '">' + (on ? '上架' : '下架') + '</span></td>' +
          '<td><button class="linkbtn" data-act="edit" data-id="' + esc(c.id) + '">编辑</button>' +
          '<button class="linkbtn" data-act="preheat" data-id="' + esc(c.id) + '">预热</button>' +
          '<button class="linkbtn" data-act="reset" data-id="' + esc(c.id) + '">重置</button>' +
          '<button class="linkbtn danger" data-act="del" data-id="' + esc(c.id) + '" data-title="' + esc(c.title) + '">删除</button></td></tr>';
      }).join('') : '<tr><td colspan="9" class="empty-row">还没有优惠券，点「新增优惠券」创建</td></tr>';

      $('c-pager').innerHTML = pagerHtml('c', cS.page, cS.size, cS.total);
      $('btn-c-prev').addEventListener('click', function () { loadCoupons(cS.page - 1); });
      $('btn-c-next').addEventListener('click', function () { loadCoupons(cS.page + 1); });
    });
  }

  /** datetime-local 需要 yyyy-MM-ddTHH:mm（不带秒） */
  function toLocalInput(t) {
    if (!t) return '';
    var s = String(t).replace(' ', 'T');
    return s.length >= 16 ? s.slice(0, 16) : s;
  }

  function editCoupon(id) {
    var row = null;
    if (id) {
      for (var i = 0; i < cS.rows.length; i++) {
        if (String(cS.rows[i].id) === String(id)) { row = cS.rows[i]; break; }
      }
    }
    var isEdit = !!id;
    var c = row || {};

    openForm({
      title: isEdit ? '编辑优惠券 #' + id : '新增优惠券',
      sub: isEdit ? '保存后会按新的时间窗口和库存重新预热' : '创建后会自动预热，用户可以立即抢',
      wide: true,
      fields: [
        { key: 'title', label: '券名称', value: c.title, full: true,
          placeholder: '如：新人专享 · 满 128 减 30' },
        { key: 'discountAmount', label: '减免金额（元）', type: 'number', value: c.discountAmount,
          placeholder: '如 30' },
        { key: 'threshold', label: '使用门槛（元）', type: 'number', value: c.threshold,
          placeholder: '如 128，0=无门槛' },
        { key: 'price', label: '购买价（元）', type: 'number', value: c.price,
          placeholder: '0 = 免费领取' },
        { key: 'totalStock', label: '总库存', type: 'number', value: c.totalStock, placeholder: '如 100' },
        { key: 'status', label: '状态', type: 'select', value: c.status === undefined ? 1 : c.status,
          options: [{ v: '1', t: '上架' }, { v: '0', t: '下架' }] },
        { key: 'startTime', label: '开始时间', type: 'datetime-local', value: toLocalInput(c.startTime) },
        { key: 'endTime', label: '结束时间', type: 'datetime-local', value: toLocalInput(c.endTime) }
      ],
      submitText: isEdit ? '保存' : '创建并预热',
      onSubmit: function (v, done) {
        var body = {
          title: v.title.trim(),
          discountAmount: v.discountAmount === '' ? null : Number(v.discountAmount),
          threshold: v.threshold === '' ? null : Number(v.threshold),
          price: v.price === '' ? 0 : Number(v.price),
          totalStock: v.totalStock === '' ? null : Number(v.totalStock),
          startTime: v.startTime,
          endTime: v.endTime,
          status: Number(v.status)
        };
        if (!body.title) { done(true, '券名称不能为空'); return; }
        if (body.discountAmount === null) { done(true, '减免金额不能为空'); return; }
        if (body.price < 0) { done(true, '购买价不能为负数'); return; }
        if (body.totalStock === null) { done(true, '总库存不能为空'); return; }
        if (!body.startTime) { done(true, '请选择开始时间'); return; }
        if (!body.endTime) { done(true, '请选择结束时间'); return; }

        var req = isEdit
          ? api('PUT', '/api/seckill/coupon/' + id, body)
          : api('POST', '/api/seckill/coupon', body);
        req.then(function (r) {
          if (r.status === 200) {
            done(false);
            toast(isEdit ? '已保存并重新预热' : '已创建并预热', 'ok');
            loadCoupons(isEdit ? cS.page : 1);
            loadCouponStock();
          } else {
            done(true, errText(r));
          }
        });
      }
    });
  }

  function delCoupon(id, title) {
    if (!confirm('确定删除优惠券「' + title + '」？\n如果已经发过券，接口会拒绝并提示改为下架。')) return;
    api('DELETE', '/api/seckill/coupon/' + id).then(function (r) {
      if (r.status === 200) { toast('已删除', 'ok'); loadCoupons(); }
      else toast(errText(r), 'err');
    });
  }

  function preheatCoupon(id) {
    api('POST', '/api/seckill/preheat/' + id).then(function (r) {
      if (r.status === 200) {
        toast('已预热，Redis 余量 ' + (r.data ? r.data.redisStock : '—'), 'ok');
        loadCouponStock();
      } else toast(errText(r), 'err');
    });
  }

  function resetCoupon(id) {
    if (!confirm('重置券 ' + id + ' 会清空该券的全部领取记录和 Redis 状态后重新预热，确定？')) return;
    api('POST', '/api/seckill/reset/' + id).then(function (r) {
      if (r.status === 200) { toast('已重置并预热', 'ok'); loadCoupons(); loadCouponStock(); }
      else toast(errText(r), 'err');
    });
  }

  function loadCouponStock() {
    var id = ($('c-id') && $('c-id').value.trim()) || '1';
    api('GET', '/api/seckill/stock/' + encodeURIComponent(id)).then(function (r) {
      if (r.status !== 200 || !r.data) {
        $('c-stock').textContent = '—';
        $('c-claimed').textContent = '—';
        $('c-state').innerHTML = '<span class="badge err">不可用</span>';
        return;
      }
      $('c-stock').textContent = r.data.redisStock;
      $('c-claimed').textContent = r.data.claimedUsers;
      $('c-state').innerHTML = '<span class="badge ok">已预热</span>';
    });
  }

  // ================= 启动 =================

  function boot() {
    // 高亮当前菜单
    Array.prototype.forEach.call(document.querySelectorAll('.side nav a[data-nav]'), function (a) {
      if (a.getAttribute('data-nav') === PAGE) a.classList.add('active');
    });

    if (!state.token) { showGate(); return; }
    $('gate').classList.add('hide');
    if ($('whoami')) $('whoami').textContent = '管理员：' + (state.user || '—');

    if (PAGE === 'overview') initOverview();
    else if (PAGE === 'users') initUsers();
    else if (PAGE === 'services') initServices();
    else if (PAGE === 'orders') initOrders();
    else if (PAGE === 'coupons') initCoupons();
  }

  function injectGate() {
    var html =
      '<div class="gate hide" id="gate">' +
      '  <form class="box" id="gateForm" aria-labelledby="gateHeading">' +
      '    <img src="../assets/paw.svg" width="36" height="36" alt="">' +
      '    <h2 id="gateHeading">门店工作台登录</h2>' +
      '    <div class="field"><label for="gUser">账号</label><input type="text" id="gUser" autocomplete="username" required></div>' +
      '    <div class="field"><label for="gPass">密码</label><input type="password" id="gPass" autocomplete="current-password" required></div>' +
      '    <div class="err" id="gateErr" role="alert"></div>' +
      '    <button class="btn primary" id="btnGateLogin" type="submit">登录</button>' +
      '  </form>' +
      '</div>' +
      '<div class="modal" id="formModal"><div class="sheet" id="formSheet"></div></div>' +
      '<div class="toasts" id="toasts"></div>';
    var holder = document.createElement('div');
    holder.innerHTML = html;
    while (holder.firstChild) document.body.appendChild(holder.firstChild);

    $('gateForm').addEventListener('submit', function (e) {
      e.preventDefault();
      if (!$('btnGateLogin').disabled) doLogin();
    });
    $('formModal').addEventListener('click', function (e) {
      if (e.target === $('formModal')) closeForm();
    });
    var lo = $('btnLogout');
    if (lo) lo.addEventListener('click', function () {
      clearAuth();
      location.href = 'index.html';
    });
  }

  injectGate();
  boot();
})();
