/* ============================================================
   毛孩洗护 · 全站公共脚本
   职责：登录态、接口调用、弹窗（登录/注册/预约）、Toast、
        服务项目加载与渲染、优惠券、我的订单
   页面通过 <body data-page="xxx"> 声明自己是谁
   ============================================================ */
(function () {
  'use strict';

  /* 页面不是从 5500 打开时（例如预览面板的静态托管地址），
     相对路径会打到静态服务器上，所以显式指向后端代理 */
  var API_BASE = (location.port === '5500') ? '' : 'http://127.0.0.1:5500';

  var LS = { token: 'pw_token', user: 'pw_user', uid: 'pw_uid' };
  var state = {
    token: localStorage.getItem(LS.token) || '',
    user: localStorage.getItem(LS.user) || '',
    uid: localStorage.getItem(LS.uid) || '',
    services: [],
    catalogLoadFailed: false,
    booking: null,
    qty: 1,
    /** 当前金额下可用的券，来自 /api/seckill/user-coupon/available */
    coupons: [],
    /** 预约弹窗里选中的 userCouponId */
    bookingCouponId: '',
    /** 待支付订单 { id, no, amount } */
    paying: null
  };

  var PAGE = document.body.getAttribute('data-page') || 'home';
  var AUTH_PAGES = {
    home: 'index.html', services: 'services.html', orders: 'orders.html',
    account: 'account.html', coupon: 'coupon.html'
  };
  var authParams = new URLSearchParams(location.search);
  var authNext = authParams.get('next');
  var authDestination = Object.prototype.hasOwnProperty.call(AUTH_PAGES, authNext)
    ? AUTH_PAGES[authNext] : AUTH_PAGES.home;

  function $(id) { return document.getElementById(id); }
  function esc(v) {
    if (v === null || v === undefined || v === '') return '';
    return String(v).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  // ================= 请求 =================
  function api(method, path, body) {
    var headers = {};
    if (state.token) headers['token'] = state.token;
    var opts = { method: method, headers: headers };
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(body);
    }
    return fetch(API_BASE + path, opts).then(function (res) {
      return res.text().then(function (text) {
        var data;
        try { data = text ? JSON.parse(text) : null; } catch (e) { data = text; }
        if (res.status === 401 && state.token) clearAuth();
        return { status: res.status, data: data };
      });
    }).catch(function () {
      return { status: 0, data: null };
    });
  }

  function errText(r, fallback) {
    if (r.status === 0) return '网络异常，请确认后端服务已启动';
    var m = r.data && (r.data.message || r.data.msg || r.data.error);
    return m || fallback || ('请求失败（' + r.status + '）');
  }

  // ================= Toast =================
  function toast(text, kind) {
    var box = $('toasts');
    if (!box) return;
    var el = document.createElement('div');
    el.className = 'toast' + (kind ? ' ' + kind : '');
    el.textContent = text;
    box.appendChild(el);
    setTimeout(function () {
      el.style.transition = 'opacity .25s';
      el.style.opacity = '0';
      setTimeout(function () { el.remove(); }, 260);
    }, 2800);
  }

  // ================= 登录态 =================
  function renderAuth() {
    var area = $('authArea');
    if (!area) return;
    if (state.token) {
      var initial = (state.user || 'U').slice(0, 1).toUpperCase();
      area.innerHTML =
        '<div class="user-chip"><span class="avatar">' + esc(initial) + '</span>' +
        '<span>' + esc(state.user) + '</span>' +
        '<button class="btn btn-ghost" style="padding:4px 10px;font-size:12.5px;margin-left:4px" id="btnLogout">退出</button></div>';
      $('btnLogout').addEventListener('click', function () {
        clearAuth();
        toast('已退出登录');
        if (PAGE === 'orders') renderOrders(null);
      });
    } else {
      area.innerHTML = '<a class="btn btn-primary" id="btnOpenLogin" href="auth.html">登录 / 注册</a>';
      if (PAGE === 'services' && location.pathname.endsWith('/service-detail.html')) {
        $('btnOpenLogin').addEventListener('click', function (e) {
          e.preventDefault();
          openAuth();
        });
      } else if (Object.prototype.hasOwnProperty.call(AUTH_PAGES, PAGE)) {
        $('btnOpenLogin').href = 'auth.html?next=' + encodeURIComponent(PAGE);
      }
    }
  }

  /**
   * 从 JWT 里解出 userId（只解 payload，不校验签名 —— 校验是网关的事）。
   *
   * 为什么要这个兜底：早期版本的登录只往 localStorage 存了 token，没存 userId。
   * 用户带着旧缓存进来时 token 有效、uid 却是空串，
   * 领券/下单就会发出 userId= 的空参数，后端只能报「服务繁忙」。
   */
  function uidFromToken(token) {
    if (!token) return '';
    try {
      var segments = token.split('.');
      if (segments.length < 2) return '';
      var part = segments[1].replace(/-/g, '+').replace(/_/g, '/');
      while (part.length % 4) part += '=';
      var binary = atob(part);
      var json = decodeURIComponent(Array.prototype.map.call(binary, function (c) {
        return '%' + ('00' + c.charCodeAt(0).toString(16)).slice(-2);
      }).join(''));
      var payload = JSON.parse(json);
      return payload.userId || '';
    } catch (e) {
      return '';
    }
  }

  function setAuth(data) {
    state.token = data.token || '';
    state.user = data.name || data.username || '';
    state.uid = data.userId || uidFromToken(data.token) || '';
    localStorage.setItem(LS.token, state.token);
    localStorage.setItem(LS.user, state.user);
    localStorage.setItem(LS.uid, state.uid);
    renderAuth();
  }

  function clearAuth() {
    state.token = ''; state.user = ''; state.uid = '';
    localStorage.removeItem(LS.token);
    localStorage.removeItem(LS.user);
    localStorage.removeItem(LS.uid);
    renderAuth();
    // 退出登录后，当前页面的数据要跟着切成「未登录」态，
    // 否则个人中心/订单页还挂着上一个人的数据
    if (PAGE === 'account') renderAccountGuest();
    if (PAGE === 'orders') renderOrders(null);
  }

  function mountAuth(container, standalone) {
    var heading = standalone ? 'h1' : 'h2';
    container.innerHTML =
      '<section class="auth-pane" aria-labelledby="authTitle">' +
      '  <div class="auth-heading">' +
      '    <' + heading + ' id="authTitle">欢迎回来</' + heading + '>' +
      (standalone ? '' : '<button class="btn btn-ghost auth-close" id="btnCloseAuth" type="button" aria-label="关闭">&times;</button>') +
      '    <p id="authSub">登录后查看预约、订单和优惠券</p>' +
      '  </div>' +
      '  <div class="tabs auth-tabs" aria-label="账号操作">' +
      '    <button type="button" data-auth-mode="login" aria-controls="pane-login">登录</button>' +
      '    <button type="button" data-auth-mode="register" aria-controls="pane-reg">注册</button>' +
      '  </div>' +
      '  <form class="auth-form" id="pane-login">' +
      '    <div class="field"><label for="lgUser">用户名</label><input type="text" id="lgUser" autocomplete="username" placeholder="请输入用户名" required></div>' +
      '    <div class="field"><label for="lgPass">密码</label><div class="auth-password"><input type="password" id="lgPass" autocomplete="current-password" placeholder="请输入密码" required><button type="button" data-auth-password="lgPass" aria-controls="lgPass">显示密码</button></div></div>' +
      '    <div class="err auth-error" id="lgErr" role="alert"></div>' +
      '    <button class="btn btn-primary auth-submit" id="btnLogin" type="submit">登录</button>' +
      '  </form>' +
      '  <form class="auth-form" id="pane-reg" hidden>' +
      '    <div class="auth-identity">' +
      '      <div class="field"><label for="rgUser">用户名</label><input type="text" id="rgUser" autocomplete="username" placeholder="字母、数字或下划线" required></div>' +
      '      <div class="field"><label for="rgName">昵称</label><input type="text" id="rgName" autocomplete="nickname" maxlength="50" placeholder="怎么称呼你" required></div>' +
      '    </div>' +
      '    <div class="field"><label for="rgPhone">手机号 <span class="auth-optional">选填</span></label><input type="tel" id="rgPhone" autocomplete="tel" inputmode="numeric" placeholder="11 位手机号" aria-describedby="rgPhoneError"><div class="err auth-error" id="rgPhoneError" role="alert"></div></div>' +
      '    <div class="field"><label for="rgPass">密码</label><div class="auth-password"><input type="password" id="rgPass" autocomplete="new-password" minlength="6" maxlength="32" placeholder="6–32 位字符" required><button type="button" data-auth-password="rgPass" aria-controls="rgPass">显示密码</button></div></div>' +
      '    <div class="err auth-error" id="rgErr" role="alert"></div>' +
      '    <button class="btn btn-primary auth-submit" id="btnRegister" type="submit">注册并登录</button>' +
      '  </form>' +
      '</section>';

    var modeButtons = container.querySelectorAll('[data-auth-mode]');
    function selectMode(mode) {
      var registering = mode === 'register';
      $('pane-login').hidden = registering;
      $('pane-reg').hidden = !registering;
      $('authTitle').textContent = registering ? '创建账号' : '欢迎回来';
      $('authSub').textContent = registering ? '注册后即可预约宠物洗护服务' : '登录后查看预约、订单和优惠券';
      modeButtons.forEach(function (button) {
        var selected = button.dataset.authMode === mode;
        button.classList.toggle('on', selected);
        button.setAttribute('aria-pressed', String(selected));
      });
      if (standalone) document.title = (registering ? '注册' : '登录') + ' · 毛孩洗护';
    }

    modeButtons.forEach(function (button) {
      button.addEventListener('click', function () {
        var mode = button.dataset.authMode;
        selectMode(mode);
        if (standalone) {
          var url = new URL(location.href);
          url.searchParams.set('mode', mode);
          history.replaceState(null, '', url);
        }
      });
    });
    selectMode(standalone && authParams.get('mode') === 'register' ? 'register' : 'login');

    container.querySelectorAll('[data-auth-password]').forEach(function (button) {
      button.addEventListener('click', function () {
        var input = $(button.dataset.authPassword);
        var visible = input.type === 'password';
        input.type = visible ? 'text' : 'password';
        button.textContent = visible ? '隐藏密码' : '显示密码';
      });
    });
    $('pane-login').addEventListener('submit', function (e) {
      e.preventDefault();
      if (!$('btnLogin').disabled) doLogin();
    });
    $('pane-reg').addEventListener('submit', function (e) {
      e.preventDefault();
      if (!$('btnRegister').disabled) doRegister();
    });
    $('rgPhone').addEventListener('input', function () {
      this.removeAttribute('aria-invalid');
      $('rgPhoneError').textContent = '';
    });
  }

  // ================= 注入弹窗 =================
  var authTrigger;
  function injectOverlays() {
    var html =
      '<dialog class="auth-dialog" id="authModal" aria-labelledby="authTitle"></dialog>' +
      '<div class="modal" id="bookModal">' +
      '  <div class="sheet">' +
      '    <h3>确认预约</h3>' +
      '    <div class="biz-row"><span class="biz-name" id="bkName">—</span><span id="bkPrice">—</span></div>' +
      '    <div class="biz-row"><span>服务时长</span><span id="bkDur">—</span></div>' +
      '    <div class="biz-row"><span>数量</span><span class="qty">' +
      '      <button id="bkMinus" aria-label="减少数量">−</button><span id="bkQty">1</span><button id="bkPlus" aria-label="增加数量">+</button></span></div>' +
      '    <div class="form-divider">服务安排</div>' +
      '    <div class="biz-row"><span>服务方式</span>' +
      '      <span class="seg" id="bkType">' +
      '        <button class="on" data-type="1">上门服务</button>' +
      '        <button data-type="2">到店服务</button>' +
      '      </span></div>' +
      '    <div class="field"><label for="bkTime">期望服务时间</label>' +
      '      <input type="datetime-local" id="bkTime"></div>' +
      '    <div id="bkHomeFields">' +
      '      <div class="field"><label for="bkContact">联系人</label>' +
      '        <input id="bkContact" placeholder="怎么称呼您"></div>' +
      '      <div class="field"><label for="bkPhone">联系电话</label>' +
      '        <input type="tel" id="bkPhone" placeholder="11 位手机号，便于美容师联系"></div>' +
      '      <div class="field"><label for="bkAddress">服务地址</label>' +
      '        <input id="bkAddress" placeholder="小区 / 楼栋 / 门牌号"></div>' +
      '    </div>' +
      '    <div class="field"><label for="bkRemark">备注（选填）</label>' +
      '      <input id="bkRemark" placeholder="如：毛孩子比较怕吹风机，希望慢一点"></div>' +
      '    <div class="form-divider">优惠与金额</div>' +
      '    <div class="biz-row"><label for="bkCoupon">优惠券</label>' +
      '      <select id="bkCoupon" class="coupon-select"><option value="">加载中…</option></select></div>' +
      '    <div class="coupon-tip" id="bkCouponTip" style="display:none">' +
      '      当前金额暂无可用券，<a href="coupon.html">去优惠活动看看 ›</a></div>' +
      '    <div class="biz-row" id="bkDiscountRow" style="display:none"><span>优惠</span>' +
      '      <span id="bkDiscount" style="color:#0f7b6c;font-weight:700">—</span></div>' +
      '    <div class="biz-row" style="font-weight:700;font-size:15px"><span>实付</span>' +
      '      <span id="bkTotal" style="color:#ff7a45">—</span></div>' +
      '    <div class="err" id="bkErr" role="alert"></div>' +
      '    <button class="btn btn-primary" id="btnConfirmBook">确认下单</button>' +
      '    <div class="tip"><a href="#" id="btnCloseBook">再看看</a></div>' +
      '  </div>' +
      '</div>' +
      '<div class="modal" id="payModal">' +
      '  <div class="sheet">' +
      '    <h3 id="payTitle">确认支付</h3>' +
      '    <div class="sub" id="paySub">演示用的模拟支付，确认后订单状态变为已付款</div>' +
      '    <div class="biz-row"><span id="payNoLabel">订单号</span><span id="payNo" style="font-size:12.5px">—</span></div>' +
      '    <div class="biz-row"><span>支付金额</span>' +
      '      <span id="payAmt" style="color:#ff7a45;font-weight:800;font-size:21px">—</span></div>' +
      '    <div class="biz-row"><span>支付方式</span><span>微信支付（模拟）</span></div>' +
      '    <div class="err" id="payErr"></div>' +
      '    <button class="btn btn-primary" id="btnConfirmPay">确认支付</button>' +
      '    <div class="tip"><a href="#" id="btnClosePay">稍后支付</a></div>' +
      '  </div>' +
      '</div>' +
      '<div class="toasts" id="toasts"></div>';

    var holder = document.createElement('div');
    holder.innerHTML = html;
    while (holder.firstChild) document.body.appendChild(holder.firstChild);

    var dialog = $('authModal');
    mountAuth(dialog, false);
    $('btnCloseAuth').addEventListener('click', function () { dialog.close(); });
    dialog.addEventListener('click', function (event) {
      if (event.target === dialog) dialog.close();
    });
    dialog.addEventListener('close', function () {
      if (authTrigger && authTrigger.isConnected) authTrigger.focus();
    });

    document.addEventListener('click', function (e) {
      if (e.target.id === 'btnCloseBook' || e.target.id === 'btnClosePay') {
        e.preventDefault();
        $('bookModal').classList.remove('show');
        $('payModal').classList.remove('show');
      }
      if (e.target.classList && e.target.classList.contains('modal')) {
        e.target.classList.remove('show');
      }
    });
    $('bkMinus').addEventListener('click', function () {
      if (state.qty > 1) { state.qty--; updateBookTotal(); loadBookingCoupons(); }
    });
    $('bkPlus').addEventListener('click', function () {
      if (state.qty < 10) { state.qty++; updateBookTotal(); loadBookingCoupons(); }
    });
    // 数量变了订单金额也变，可用券集合会跟着变（门槛），所以要重新查
    $('bkCoupon').addEventListener('change', function () {
      state.bookingCouponId = this.value;
      updateBookTotal();
    });
    $('bkType').addEventListener('click', function (e) {
      var b = e.target.closest('button[data-type]');
      if (!b) return;
      state.serviceType = Number(b.getAttribute('data-type'));
      setTypeButtons(state.serviceType);
    });
    $('btnConfirmBook').addEventListener('click', confirmBooking);
    $('bkPhone').addEventListener('input', function () {
      if (/^1[3-9]\d{9}$/.test(this.value.trim()) && $('bkErr').textContent === '请填写正确的 11 位手机号') {
        $('bkErr').textContent = '';
      }
    });
    $('btnConfirmPay').addEventListener('click', confirmPay);
  }

  // ================= 登录 / 注册 =================
  function openAuth() {
    var dialog = $('authModal');
    if (dialog.open) return;
    authTrigger = document.activeElement;
    $('lgErr').textContent = '';
    $('rgErr').textContent = '';
    dialog.showModal();
  }

  function setAuthPending(button, pending, text) {
    button.textContent = text;
    button.disabled = pending;
    button.closest('.auth-pane').querySelectorAll('[data-auth-mode]').forEach(function (tab) {
      tab.disabled = pending;
    });
  }

  function finishAuth(data, message) {
    setAuth(data);
    if (PAGE === 'auth') {
      location.replace(authDestination);
      return;
    }
    $('authModal').close();
    toast(message, 'ok');
    if (PAGE === 'orders') loadOrders();
    if (PAGE === 'account') loadAccount();
  }

  function doLogin() {
    var u = $('lgUser').value.trim();
    var p = $('lgPass').value;
    $('lgErr').textContent = '';
    if (!u || !p) { $('lgErr').textContent = '请输入账号和密码'; return; }

    var btn = $('btnLogin');
    setAuthPending(btn, true, '正在登录…');
    api('POST', '/api/user/login?username=' + encodeURIComponent(u) + '&password=' + encodeURIComponent(p)).then(function (r) {
      setAuthPending(btn, false, '登录');
      if (r.status === 200 && r.data && r.data.token) {
        finishAuth(r.data, '欢迎回来，' + (r.data.name || r.data.username));
      } else if (r.status === 401) {
        $('lgErr').textContent = '账号或密码不正确';
      } else if (r.status === 0) {
        $('lgErr').textContent = '服务连接失败，请确认后端已启动';
      } else {
        $('lgErr').textContent = errText(r, '登录失败');
      }
    });
  }

  function doRegister() {
    var body = {
      username: $('rgUser').value.trim(),
      password: $('rgPass').value,
      name: $('rgName').value.trim(),
      phone: $('rgPhone').value.trim()
    };
    $('rgErr').textContent = '';
    if (!/^[A-Za-z0-9_]{3,20}$/.test(body.username)) {
      $('rgErr').textContent = '用户名需为 3–20 位字母、数字或下划线';
      $('rgUser').focus();
      return;
    }
    if (!body.name) { $('rgErr').textContent = '请输入昵称'; $('rgName').focus(); return; }
    if (!body.password.trim()) { $('rgErr').textContent = '请输入密码'; $('rgPass').focus(); return; }
    if (body.phone && !/^1\d{10}$/.test(body.phone)) {
      $('rgPhoneError').textContent = '请输入以 1 开头的 11 位手机号';
      $('rgPhone').setAttribute('aria-invalid', 'true');
      $('rgPhone').focus();
      return;
    }
    if (!body.phone) delete body.phone;

    var btn = $('btnRegister');
    setAuthPending(btn, true, '正在创建账号…');
    api('POST', '/api/user/register', body).then(function (r) {
      setAuthPending(btn, false, '注册并登录');
      if (r.status === 200 && r.data && r.data.token) {
        finishAuth(r.data, '注册成功，已为你自动登录');
      } else if (r.status === 409) {
        $('rgErr').textContent = '这个用户名已经被注册了';
      } else if (r.status === 0) {
        $('rgErr').textContent = '服务连接失败，请确认后端已启动';
      } else {
        $('rgErr').textContent = errText(r, '注册失败');
      }
    });
  }

  // ================= 服务项目 =================
  var ICONS = [
    '<path d="M12 13c2.6 0 5 1.9 5 4.3 0 1.6-1.3 2.7-2.9 2.7-.9 0-1.5-.3-2.1-.3s-1.2.3-2.1.3C8.3 20 7 18.9 7 17.3 7 14.9 9.4 13 12 13Zm-6.1-3.6c1.1.3 1.8 1.6 1.5 2.9-.3 1.3-1.4 2.1-2.5 1.9-1.1-.3-1.8-1.6-1.5-2.9.3-1.3 1.4-2.1 2.5-1.9Zm12.2 0c1.1-.3 2.2.6 2.5 1.9.3 1.3-.4 2.6-1.5 2.9-1.1.3-2.2-.6-2.5-1.9-.3-1.3.4-2.6 1.5-2.9ZM9.2 4.6c1.1.2 1.9 1.4 1.7 2.7-.2 1.3-1.2 2.1-2.3 1.9-1.1-.2-1.9-1.4-1.7-2.7.2-1.3 1.2-2.1 2.3-1.9Zm5.6 0c1.1-.2 2.1.6 2.3 1.9.2 1.3-.6 2.5-1.7 2.7-1.1.2-2.1-.6-2.3-1.9-.2-1.3.6-2.5 1.7-2.7Z"/>',
    '<path d="M7 3h10a3 3 0 0 1 3 3v12a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3Zm0 2a1 1 0 0 0-1 1v12a1 1 0 0 0 1 1h10a1 1 0 0 0 1-1V6a1 1 0 0 0-1-1H7Zm2 3h6v2H9V8Zm0 4h6v2H9v-2Z"/>',
    '<path d="M12 2 4 6v6c0 5 3.4 9.3 8 10 4.6-.7 8-5 8-10V6l-8-4Zm-1.2 13.2-3.3-3.3 1.4-1.4 1.9 1.9 4.7-4.7 1.4 1.4-6.1 6.1Z"/>'
  ];

  function svcCard(s, i) {
    var duration = Number(s.durationMinutes) > 0;
    return '<article class="svc">' +
      '<div class="icon" aria-hidden="true"><svg viewBox="0 0 24 24">' + ICONS[(s.category === 'wash' ? 0 : s.category === 'beauty' ? 1 : s.category === 'care' ? 2 : i) % ICONS.length] + '</svg></div>' +
      '<h3>' + esc(s.name) + '</h3>' +
      '<div class="desc">' + (s.subtitle ? esc(s.subtitle) : '') + '</div>' +
      '<div class="meta"><span class="price"><small>¥</small>' + esc(s.price) + '</span>' +
      (duration ? '<span class="dur">约 ' + esc(s.durationMinutes) + ' 分钟</span>' : '') + '</div>' +
      '<div class="svc-actions">' +
      '<button class="btn btn-primary" data-book="' + esc(s.id) + '">立即预约</button>' +
      '<a class="btn btn-ghost" href="service-detail.html?id=' + esc(s.id) + '">详情</a>' +
      '</div>' +
      '</article>';
  }

  function loadServices() {
    return api('GET', '/api/catalog/list?page=1&size=50').then(function (r) {
      state.catalogLoadFailed = r.status !== 200 || !r.data;
      if (state.catalogLoadFailed) return [];
      state.services = (r.data.records || []).filter(function (s) { return s.status === 'ON_SALE'; });
      // 后端按 id 倒序（管理端习惯"最新的在前"），但用户端的展示顺序应该按上线先后，
      // 否则首页「热门服务」会变成最新加的几个低价小项目。
      state.services.sort(function (a, b) { return Number(a.id) - Number(b.id); });
      var counter = $('statSvc');
      if (counter) counter.textContent = state.services.length || '—';
      return state.services;
    });
  }

  function renderInto(el, list) {
    if (!el) return;
    if (!list.length) {
      el.innerHTML = '<div class="loading" style="grid-column:1/-1">暂无在售服务项目</div>';
      return;
    }
    el.innerHTML = list.map(svcCard).join('');
  }

  // ================= 预约 =================
  function openBook(id) {
    if (!state.token) {
      toast('请先登录再预约');
      openAuth();
      return;
    }
    var svc = null;
    for (var i = 0; i < state.services.length; i++) {
      if (String(state.services[i].id) === String(id)) { svc = state.services[i]; break; }
    }
    if (!svc) { toast('服务信息加载中，请稍后再试', 'err'); return; }

    state.booking = svc;
    state.qty = 1;
    state.bookingCouponId = '';
    state.coupons = [];
    $('bkName').textContent = svc.name;
    $('bkPrice').textContent = '¥' + svc.price + ' / 次';
    $('bkDur').textContent = svc.durationMinutes + ' 分钟';
    $('bkQty').textContent = '1';
    $('bkTotal').textContent = '¥' + svc.price;
    $('bkErr').textContent = '';
    $('bkDiscountRow').style.display = 'none';
    $('bkCoupon').disabled = true;
    $('bkCoupon').innerHTML = '<option value="">加载中…</option>';
    $('bkCouponTip').style.display = 'none';

    // 预约信息：默认上门，时间给「明天同一时段」，比让用户从空白开始填友好
    state.serviceType = 1;
    setTypeButtons(1);
    var d = new Date();
    d.setDate(d.getDate() + 1);
    d.setMinutes(0, 0, 0);
    $('bkTime').value = localISO(d);
    $('bkContact').value = state.user || '';
    $('bkPhone').value = '';
    $('bkAddress').value = '';
    $('bkRemark').value = '';

    $('bookModal').classList.add('show');

    loadBookingCoupons();
  }

  /**
   * 按当前金额查可用券。
   *
   * 金额 = 单价 × 数量，数量一变就要重查 —— 因为券有门槛，
   * 买 1 次可能不够 128 用不了券，买 2 次就够了。
   */
  function loadBookingCoupons() {
    if (!state.booking || !state.uid) return;
    var amount = Number(state.booking.price) * state.qty;
    var sel = $('bkCoupon');
    if (!sel) return;

    api('GET', '/api/seckill/user-coupon/available?amount=' + amount).then(function (r) {
      var list = (r.status === 200 && r.data) ? r.data : [];
      state.coupons = list;

      // 记下之前的选择：数量变化后它可能已经不满足门槛了
      var keep = state.bookingCouponId;

      if (!list.length) {
        sel.disabled = true;
        sel.innerHTML = '<option value="">当前金额暂无可用券</option>';
        state.bookingCouponId = '';
      } else {
        sel.disabled = false;
        sel.innerHTML = '<option value="">不使用优惠券</option>' + list.map(function (c) {
          return '<option value="' + esc(c.userCouponId) + '">' + esc(c.title) +
            '（减 ¥' + esc(c.discountAmount) + '）</option>';
        }).join('');

        var stillValid = false;
        for (var i = 0; i < list.length; i++) {
          if (String(list[i].userCouponId) === String(keep)) { stillValid = true; break; }
        }
        state.bookingCouponId = stillValid ? String(keep) : '';
        sel.value = state.bookingCouponId;
      }

      // 一张都不能用时给个出口，否则用户只会看到「暂无可用券」却不知道怎么解决
      var tip = $('bkCouponTip');
      if (tip) tip.style.display = list.length ? 'none' : 'block';

      updateBookTotal();
    });
  }

  /** 当前选中的券能减多少（不超过订单金额） */
  function currentDiscount() {
    if (!state.bookingCouponId) return 0;
    var original = state.booking ? Number(state.booking.price) * state.qty : 0;
    for (var i = 0; i < state.coupons.length; i++) {
      if (String(state.coupons[i].userCouponId) === String(state.bookingCouponId)) {
        return Math.min(Number(state.coupons[i].discountAmount), original);
      }
    }
    return 0;
  }

  function updateBookTotal() {
    if (!state.booking) return;
    var original = Number(state.booking.price) * state.qty;
    var discount = currentDiscount();
    var pay = Math.max(0, original - discount);

    $('bkQty').textContent = state.qty;
    $('bkTotal').textContent = '¥' + (pay % 1 === 0 ? pay : pay.toFixed(2));
    $('bkDiscountRow').style.display = discount > 0 ? 'flex' : 'none';
    $('bkDiscount').textContent = '-¥' + (discount % 1 === 0 ? discount : discount.toFixed(2));
  }

  // ================= 支付 =================
  // 两种支付共用同一个弹窗：订单支付、购券支付。
  // state.paying.type 区分，避免为了一个弹窗写两套 UI。
  function openPay(orderId, orderNo, amount) {
    state.paying = { type: 'order', id: orderId, no: orderNo, amount: amount };
    $('payTitle').textContent = '确认支付';
    $('paySub').textContent = '演示用的模拟支付，确认后订单状态变为已付款';
    $('payNoLabel').textContent = '订单号';
    $('payNo').textContent = orderNo || '—';
    $('payAmt').textContent = '¥' + amount;
    $('payErr').textContent = '';
    $('payModal').classList.add('show');
  }

  /** 购券支付：抢到资格后必须付款，券才真正到账 */
  function openCouponPay(couponNo, price) {
    state.paying = { type: 'coupon', couponNo: couponNo, amount: price };
    $('payTitle').textContent = '支付券款';
    $('paySub').textContent = '付款后优惠券才到账，可在「我的」查看';
    $('payNoLabel').textContent = '券码';
    $('payNo').textContent = couponNo || '—';
    $('payAmt').textContent = '¥' + price;
    $('payErr').textContent = '';
    $('payModal').classList.add('show');
  }

  function confirmPay() {
    if (!state.paying) return;
    if (!state.token || !state.uid) {
      $('payErr').textContent = '登录状态已失效，请重新登录';
      return;
    }

    var btn = $('btnConfirmPay');
    btn.disabled = true;
    btn.textContent = '支付中…';
    $('payErr').textContent = '';

    var paying = state.paying;
    var req;
    if (paying.type === 'coupon') {
      req = api('POST', '/api/seckill/user-coupon/pay?couponNo=' +
        encodeURIComponent(paying.couponNo));
    } else {
      req = api('POST', '/api/order/' + encodeURIComponent(paying.id) +
        '/pay');
    }

    req.then(function (r) {
      btn.disabled = false;
      btn.textContent = '确认支付';

      if (r.status === 200) {
        $('payModal').classList.remove('show');
        state.paying = null;

        if (paying.type === 'coupon') {
          toast('支付成功，优惠券已到账', 'ok');
          loadCouponList();
          if (PAGE === 'account') loadAccount();
        } else {
          toast('支付成功，订单已确认', 'ok');
          loadOrders();
        }
        return;
      }

      if (r.status === 425) {
        // 券还在 MQ 队列里没落库，等一秒再来
        $('payErr').textContent = '券正在发放中，请稍等 1~2 秒再点一次';
        return;
      }
      if (r.status === 409) {
        $('payErr').textContent = errText(r, '订单当前不可支付');
        return;
      }
      $('payErr').textContent = errText(r, '支付失败，请稍后重试');
    });
  }

  /** Date -> 'yyyy-MM-ddTHH:mm'（datetime-local 控件要这个格式，且不能用本地时区偏移） */
  function localISO(d) {
    var p = function (n) { return n < 10 ? '0' + n : n; };
    return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) +
      'T' + p(d.getHours()) + ':' + p(d.getMinutes());
  }

  function setTypeButtons(type) {
    var group = $('bkType');
    if (!group) return;
    Array.prototype.forEach.call(group.querySelectorAll('button'), function (b) {
      b.classList.toggle('on', b.getAttribute('data-type') === String(type));
    });
    // 到店不需要地址，隐藏起来减少填写负担
    var home = $('bkHomeFields');
    if (home) home.style.display = type === 1 ? 'block' : 'none';
  }

  function confirmBooking() {
    if (!state.booking) return;
    if (!state.token || !state.uid) {
      toast('登录状态已失效，请重新登录', 'err');
      clearAuth();
      openAuth();
      return;
    }
    var btn = $('btnConfirmBook');
    $('bkErr').textContent = '';

    // 预约信息先在前端校验一遍：少发一次请求，服务端的错误提示也更精准
    var type = state.serviceType;
    var when = $('bkTime').value;
    if (!when) {
      $('bkErr').textContent = '请选择期望的服务时间';
      return;
    }
    var contact = $('bkContact').value.trim();
    var phone = $('bkPhone').value.trim();
    var addr = $('bkAddress').value.trim();
    if (type === 1) {
      if (!contact) { $('bkErr').textContent = '上门服务需要填写联系人'; return; }
      if (!/^1[3-9]\d{9}$/.test(phone)) {
        $('bkErr').textContent = '请填写正确的 11 位手机号';
        return;
      }
      if (!addr) { $('bkErr').textContent = '上门服务需要填写服务地址'; return; }
    }

    btn.disabled = true;
    var reqId = 'web' + Date.now();
    var path = '/api/order/create?dishId=' + encodeURIComponent(state.booking.id) +
               '&count=' + state.qty +
               '&requestId=' + encodeURIComponent(reqId) +
               '&serviceType=' + type +
               '&appointmentTime=' + encodeURIComponent(when) +
               '&contactName=' + encodeURIComponent(contact) +
               '&contactPhone=' + encodeURIComponent(phone) +
               '&address=' + encodeURIComponent(addr) +
               '&remark=' + encodeURIComponent($('bkRemark').value.trim());
    // 不选券时不要拼接空参数（空串会走 Spring 的参数转换分支）
    if (state.bookingCouponId) {
      path += '&userCouponId=' + encodeURIComponent(state.bookingCouponId);
    }

    api('POST', path).then(function (r) {
      btn.disabled = false;
      var d = r.data || {};
      if (r.status === 200 && d.orderNo) {
        $('bookModal').classList.remove('show');
        toast('下单成功，请完成支付', 'ok');
        if (PAGE === 'orders') loadOrders();
        // 直接进入支付，形成「下单 -> 支付」的完整闭环
        if (d.orderId) openPay(d.orderId, d.orderNo, d.amount);
      } else if (r.status === 0) {
        $('bkErr').textContent = '预约服务暂不可用，请稍后再试';
      } else if (r.status === 409) {
        $('bkErr').textContent = errText(r, '这笔请求已提交过了');
      } else {
        $('bkErr').textContent = errText(r, '预约失败，请稍后重试');
      }
    });
  }

  // ================= 优惠券（限时秒杀） =================
  //
  // 券本身就是秒杀：有开始/结束时间、有库存、抢完即止，后端用 Redis + Lua 扛并发。
  // 前端只负责把「限时」这件事表达出来：倒计时、抢购进度、按钮状态。
  //
  // 能不能抢不在这里判断 —— 以 Lua 的返回为准，前端算错了会误导用户。
  var couponState = { list: [], base: 0, timer: null, reloading: false, mine: {} };

  function loadCouponList() {
    var box = $('couponList');
    if (!box || couponState.reloading) return;
    couponState.reloading = true;

    api('GET', '/api/seckill/coupon/sale').then(function (r) {
      couponState.reloading = false;
      if (r.status !== 200 || !Array.isArray(r.data)) {
        box.innerHTML = '<div class="empty">优惠活动暂时加载失败，请稍后重试</div>';
        return;
      }
      couponState.list = r.data;
      // 用「拿到数据的时刻」当倒计时基准，避免用绝对时间受本地时钟偏差影响
      couponState.base = Date.now();

      if (state.token && state.uid) {
        api('GET', '/api/seckill/my').then(function (mr) {
          var mine = {};
          var owned = (mr.status === 200 && mr.data && mr.data.coupons) ? mr.data.coupons : [];
          for (var i = 0; i < owned.length; i++) {
            mine[owned[i].couponId] = true;
          }
          couponState.mine = mine;
          renderCoupons();
        });
      } else {
        couponState.mine = {};
        renderCoupons();
      }

      startCountdown();
    });
  }

  function pad2(n) {
    return n < 10 ? '0' + n : '' + n;
  }

  /** 秒数格式化成 时:分:秒，超过一天补上「N天 」 */
  function fmtLeft(sec) {
    var s = Math.max(0, Math.floor(Number(sec) || 0));
    var d = Math.floor(s / 86400);
    var h = Math.floor(s % 86400 / 3600);
    var m = Math.floor(s % 3600 / 60);
    var hms = pad2(h) + ':' + pad2(m) + ':' + pad2(s % 60);
    return d > 0 ? d + '天 ' + hms : hms;
  }

  function startCountdown() {
    if (couponState.timer) clearInterval(couponState.timer);
    couponState.timer = setInterval(tickCountdown, 1000);
  }

  function tickCountdown() {
    var elapsed = Math.floor((Date.now() - couponState.base) / 1000);
    var needReload = false;

    for (var i = 0; i < couponState.list.length; i++) {
      var c = couponState.list[i];
      if (c.phase === 'ENDED') continue;

      var left = (c.phase === 'UPCOMING' ? c.startsIn : c.endsIn) - elapsed;
      var el = document.querySelector('[data-cd="' + c.id + '"]');
      if (el) el.textContent = fmtLeft(left);

      // 有券刚好到点：活动开始或结束了，状态得重新拉
      if (left <= 0) needReload = true;
    }

    if (needReload && !couponState.reloading) {
      loadCouponList();
    }
  }

  function renderCoupons() {
    var box = $('couponList');
    if (!box) return;

    var list = couponState.list;
    if (!list.length) {
      box.innerHTML = '<div class="empty">当前没有进行中的优惠活动，下次再来看看</div>';
      return;
    }

    box.innerHTML = list.map(function (c) {
      var phase = String(c.phase || 'ONGOING');
      var remaining = Number(c.remaining) || 0;
      var percent = Math.min(100, Number(c.soldPercent) || 0);
      var owned = !!couponState.mine[c.id];
      var price = Number(c.price) || 0;

      var btnText;
      var disabled = true;
      var cls = phase.toLowerCase();

      if (phase === 'ENDED') {
        btnText = '活动已结束';
      } else if (phase === 'UPCOMING') {
        btnText = '即将开始';
      } else if (remaining <= 0) {
        btnText = '已抢光';
        cls = 'soldout';
      } else if (owned) {
        btnText = '已领取';
        cls = 'owned';
      } else {
        // 券不是白送的：有价格就在按钮上直接写出来，别让用户点了才知道要付钱
        btnText = price > 0 ? ('¥' + price + ' 抢购') : '免费领取';
        disabled = false;
      }

      var timeHtml;
      if (phase === 'ENDED') {
        timeHtml = '<span class="sk-end">已于 ' + esc(c.endTimeText) + ' 结束</span>';
      } else {
        var label = phase === 'UPCOMING' ? '距开始' : '距结束';
        var init = phase === 'UPCOMING' ? c.startsIn : c.endsIn;
        timeHtml = '<span>' + label + ' <b data-cd="' + esc(c.id) + '">' + fmtLeft(init) + '</b></span>';
      }

      var stockHtml = remaining > 0
        ? '<span class="sk-stock">仅剩 <b>' + remaining + '</b> 张</span>'
        : '<span class="sk-stock out">已抢光</span>';

      return '<article class="sk-card ' + cls + '">' +
        '<div class="sk-tag">限时秒杀</div>' +
        '<div class="sk-left">' +
        '  <div class="sk-amt"><small>¥</small>' + esc(c.discountAmount) + '</div>' +
        '  <div class="sk-cond">满 ' + esc(c.threshold) + ' 元可用</div>' +
        (price > 0 ? '  <div class="sk-price">券价 ¥' + price + '</div>' : '') +
        '</div>' +
        '<div class="sk-right">' +
        '  <h3>' + esc(c.title) + '</h3>' +
        '  <div class="sk-time">' + timeHtml + '</div>' +
        '  <div class="sk-bar"><i style="width:' + percent + '%"></i></div>' +
        '  <div class="sk-meta"><span>已抢 ' + percent + '%</span>' + stockHtml + '</div>' +
        '  <button class="btn btn-primary sk-btn" data-grab="' + esc(c.id) + '"' +
             (disabled ? ' disabled' : '') + '>' + btnText + '</button>' +
        '</div>' +
        '</article>';
    }).join('');
  }

  function grabCoupon(couponId) {
    if (!state.token) { toast('请先登录再抢券', 'err'); openAuth(); return; }
    // uid 为空说明本地登录态是残缺的，带着空 userId 发出去后端只会返回「服务繁忙」
    if (!state.uid) {
      toast('登录状态已失效，请重新登录', 'err');
      clearAuth();
      openAuth();
      return;
    }
    api('POST', '/api/seckill/' + encodeURIComponent(couponId)).then(function (r) {
      var d = r.data || {};
      if (r.status === 200 && d.success) {
        if (d.needPay) {
          // 抢到的是「购买资格」，付了钱券才到账
          openCouponPay(d.couponNo, d.price);
        } else {
          toast('抢到了！券已到账', 'ok');
          loadCouponList();
        }
      } else if (r.status === 409) {
        toast('每人限抢一张，你已经领过了');
      } else if (r.status === 503) {
        toast(d.message || '已经抢光了，下次早点来');
      } else if (r.status === 403) {
        toast(d.message || '活动暂未开始');
      } else if (r.status === 0) {
        toast('优惠服务暂不可用', 'err');
      } else {
        toast(errText(r, '抢券失败'), 'err');
      }
    });
  }

  // ================= 我的订单 =================
  var STATUS = { 1: '待付款', 2: '待服务', 3: '服务中', 4: '待确认', 5: '已完成', 6: '已取消', 7: '已退款' };

  function renderOrders(records) {
    var area = $('orderArea');
    if (!area) return;

    if (!state.token) {
      area.innerHTML = '<div class="empty"><svg viewBox="0 0 24 24"><path d="M6 2h9l4 4v16H6V2Zm8 1.5V7h3.5L14 3.5ZM8 11h9v1.6H8V11Zm0 4h9v1.6H8V15Z"/></svg>' +
        '登录后查看你的订单<br><br><button class="btn btn-primary" id="btnOrderLogin">去登录</button></div>';
      var b = $('btnOrderLogin');
      if (b) b.addEventListener('click', openAuth);
      return;
    }
    if (records === null) {
      area.innerHTML = '<div class="empty">订单暂时无法加载，请稍后重试</div>';
      return;
    }
    if (!records.length) {
      area.innerHTML = '<div class="empty"><svg viewBox="0 0 24 24"><path d="M6 2h9l4 4v16H6V2Zm8 1.5V7h3.5L14 3.5ZM8 11h9v1.6H8V11Zm0 4h9v1.6H8V15Z"/></svg>' +
        '还没有订单<br><br><a class="btn btn-primary" href="services.html">去挑选服务</a></div>';
      return;
    }
    area.innerHTML = '<div class="orders">' + records.map(function (o) {
      var cls = o.status === 1 ? 'wait' : (o.status === 6 ? 'off' : 'ok');
      var payBtn = '';
      if (o.status === 1) {
        payBtn = '<button class="btn-pay-sm" data-pay="' + esc(o.id) + '" data-no="' + esc(o.number) +
          '" data-amt="' + esc(o.amount) + '">去支付</button>';
      }
      // 待付款可取消，待服务和服务中可申请退款。
      if (o.status === 1) {
        payBtn += '<button class="btn-cancel-sm" data-cancel="' + esc(o.id) +
          '" data-no="' + esc(o.number) + '">取消订单</button>';
      }
      if (canRefund(o.status)) {
        payBtn += '<button class="btn-refund-sm" data-refund="' + esc(o.id) +
          '" data-no="' + esc(o.number) + '">申请退款</button>';
      }
      // 预约信息放在列表里，用户不用点进详情就能看到「什么时候、上门还是到店」
      var bookLine = '';
      if (o.appointmentTime) {
        bookLine = '<div class="sub">' + svcTypeText(o.serviceType) + ' · ' +
          esc(String(o.appointmentTime).replace('T', ' ').slice(0, 16)) + '</div>';
      }
      return '<div class="order">' +
        '<div><div class="no">' + esc(o.number) + '</div>' +
        bookLine +
        '<div class="sub">下单时间 ' + esc(String(o.orderTime).replace('T', ' ')) + '</div></div>' +
        '<div class="right"><div class="amt">¥' + esc(o.amount) + '</div>' +
        '<span class="tag ' + cls + '">' + (STATUS[o.status] || '未知') + '</span>' +
        payBtn +
        '<button class="link-detail" data-order="' + esc(o.id) + '">查看详情 ›</button></div>' +
        '</div>';
    }).join('') + '</div>';
  }

  // ================= 订单详情弹层 =================
  function statusClass(s) {
    if (s === 1) return 'wait';
    if (s === 6 || s === 7) return 'off';
    return 'ok';
  }

  /** 待确认和已完成订单需要走售后流程。 */
  function canRefund(status) {
    return status === 2 || status === 3;
  }

  function svcTypeText(t) {
    return Number(t) === 2 ? '到店服务' : '上门服务';
  }

  function openCancel(id, number) {
    if (!window.confirm('确定取消订单 ' + number + ' 吗？\n取消后名额会释放给其他毛孩子。')) return;

    api('POST', '/api/order/' + encodeURIComponent(id) + '/cancel?reason=' +
        encodeURIComponent('用户主动取消')).then(function (r) {
      if (r.status === 200) {
        toast('订单已取消，名额已释放', 'ok');
        loadOrders();
        if (PAGE === 'account') loadAccount();
      } else {
        toast(errText(r, '取消失败'), 'err');
      }
    });
  }

  function openRefund(id, number) {
    var reason = window.prompt('申请退款 #' + number + '\n请简单说明原因（可留空）：',
      '临时有事，改天再约');
    if (reason === null) return;

    api('POST', '/api/order/' + encodeURIComponent(id) + '/refund?reason=' +
        encodeURIComponent(reason)).then(function (r) {
      if (r.status === 200) {
        toast('退款已提交，优惠券和名额已退回', 'ok');
        loadOrders(1);
        if (PAGE === 'account') loadAccount();
      } else {
        toast(errText(r, '退款失败'), 'err');
      }
    });
  }

  function ensureOrderModal() {
    var modal = $('orderModal');
    if (modal) return modal;

    modal = document.createElement('div');
    modal.className = 'modal';
    modal.id = 'orderModal';
    modal.innerHTML =
      '<div class="sheet sheet-wide">' +
      '  <div class="od-head">' +
      '    <div><h3>订单详情</h3><div class="sub" id="odNo">—</div></div>' +
      '    <button class="od-close" id="odClose" aria-label="关闭">×</button>' +
      '  </div>' +
      '  <div id="odBody"><div class="loading">正在加载…</div></div>' +
      '</div>';
    document.body.appendChild(modal);

    modal.addEventListener('click', function (e) {
      if (e.target === modal || e.target.id === 'odClose') modal.classList.remove('show');
    });
    return modal;
  }

  function openOrderDetail(id) {
    var modal = ensureOrderModal();
    modal.classList.add('show');
    $('odNo').textContent = '订单 #' + id;
    $('odBody').innerHTML = '<div class="loading">正在加载…</div>';

    api('GET', '/api/order/' + encodeURIComponent(id)).then(function (r) {
      if (r.status !== 200 || !r.data) {
        $('odBody').innerHTML = '<div class="empty">订单详情加载失败' +
          (r.status === 404 ? '，订单可能已被删除' : '，请稍后重试') + '</div>';
        return;
      }
      renderOrderDetail(r.data);
    });
  }

  function renderOrderDetail(o) {
    $('odNo').textContent = '订单号 ' + (o.number || '—');

    var rows = (o.details || []).map(function (d) {
      return '<tr><td>' + esc(d.name || ('服务 #' + d.dishId)) + '</td>' +
        '<td class="mono">× ' + esc(d.number) + '</td>' +
        '<td class="mono">¥' + esc(d.amount) + '</td></tr>';
    }).join('');

    var html =
      '<div class="od-meta">' +
      '  <div><span>下单时间</span><b>' + esc(String(o.orderTime || '').replace('T', ' ')) + '</b></div>' +
      '  <div><span>订单状态</span><b><span class="tag ' + statusClass(o.status) + '">' +
           (STATUS[o.status] || '未知') + '</span></b></div>' +
      '  <div><span>订单金额</span><b class="od-amt">¥' + esc(o.amount) + '</b></div>' +
      '</div>';

    // 预约信息：这是洗护订单最关键的履约信息，必须显眼
    if (o.appointmentTime) {
      html += '<div class="od-book">' +
        '<div class="t">服务安排</div>' +
        '<div class="row"><span>服务方式</span><b>' + svcTypeText(o.serviceType) + '</b></div>' +
        '<div class="row"><span>预约时间</span><b>' +
          esc(String(o.appointmentTime).replace('T', ' ').slice(0, 16)) + '</b></div>' +
        (o.contactName ? '<div class="row"><span>联系人</span><b>' +
          esc(o.contactName) + '　' + esc(o.contactPhone || '') + '</b></div>' : '') +
        (o.address ? '<div class="row"><span>服务地址</span><b>' + esc(o.address) + '</b></div>' : '') +
        (o.remark ? '<div class="row"><span>备注</span><b>' + esc(o.remark) + '</b></div>' : '') +
        '</div>';
    }

    if (o.refundTime) {
      html += '<div class="od-note warn">已于 ' +
        esc(String(o.refundTime).replace('T', ' ').slice(0, 16)) + ' 退款' +
        (o.refundReason ? '（' + esc(o.refundReason) + '）' : '') +
        '，优惠券与名额已退回</div>';
    }

    if (rows) {
      html += '<table class="od-table"><thead><tr><th>服务项目</th><th>数量</th><th>金额</th></tr></thead>' +
        '<tbody>' + rows + '</tbody></table>';
    } else {
      html += '<div class="od-note">暂无服务明细</div>';
    }

    if (o.status === 6 && o.cancelReason) {
      html += '<div class="od-note warn">取消原因：' + esc(o.cancelReason) + '</div>';
    }

    var discount = Number(o.discountAmount || 0);
    if (discount > 0) {
      var original = o.originalAmount == null ? o.amount : o.originalAmount;
      html += '<div class="od-discount">订单原价 ¥' + esc(original) +
        '　优惠券抵扣 <em>-¥' + esc(discount) + '</em></div>';
    }

    html += '<div class="od-total">实付 <b>¥' + esc(o.amount) + '</b></div>';
    $('odBody').innerHTML = html;
  }

  /** 订单分页：每页 6 条。订单多了以后 20 条一屏太长，翻起来很痛苦 */
  var oP = { page: 1, size: 6, total: 0 };

  function loadOrders(page) {
    if (!state.token || !state.uid) { renderOrders(null); return Promise.resolve(); }
    if (page) oP.page = page;

    return api('GET', '/api/order/list?page=' + oP.page + '&size=' + oP.size).then(function (r) {
      if (r.status === 200 && r.data) {
        oP.total = r.data.total || 0;
        renderOrders(r.data.records || []);
        renderOrderPager();
      } else {
        renderOrders(null);
      }
    });
  }

  function renderOrderPager() {
    var box = $('orderPager');
    if (!box) return;

    var pages = Math.ceil(oP.total / oP.size) || 1;
    if (pages <= 1) {
      box.innerHTML = oP.total ? '共 ' + oP.total + ' 条订单' : '';
      return;
    }

    var html = '<button class="pg-btn" data-pg="' + (oP.page - 1) + '"' +
      (oP.page <= 1 ? ' disabled' : '') + '>上一页</button>';

    // 页码窗口：只显示当前页附近的页，避免页数多时按钮撑爆一行
    var start = Math.max(1, oP.page - 2);
    var end = Math.min(pages, start + 4);
    start = Math.max(1, end - 4);
    for (var i = start; i <= end; i++) {
      html += '<button class="pg-btn' + (i === oP.page ? ' on' : '') +
        '" data-pg="' + i + '">' + i + '</button>';
    }

    html += '<button class="pg-btn" data-pg="' + (oP.page + 1) + '"' +
      (oP.page >= pages ? ' disabled' : '') + '>下一页</button>';
    html += '<span class="pg-info">共 ' + oP.total + ' 条 / 第 ' + oP.page + ' 页</span>';
    box.innerHTML = html;

    Array.prototype.forEach.call(box.querySelectorAll('[data-pg]'), function (b) {
      b.addEventListener('click', function () {
        var p = Number(b.getAttribute('data-pg'));
        if (p >= 1 && p <= pages && p !== oP.page) loadOrders(p);
      });
    });
  }

  // ================= 个人中心 =================
  var accState = { coupons: [], tab: 'all' };

  var ACC_STATE_LABEL = { available: '可使用', pending: '待支付', used: '已使用', expired: '已过期' };

  function loadAccount() {
    if (!state.token || !state.uid) {
      renderAccountGuest();
      return;
    }

    api('GET', '/api/user/' + encodeURIComponent(state.uid)).then(function (r) {
      renderAccountUser((r.status === 200 && r.data) ? r.data : null);
    });

    api('GET', '/api/seckill/my').then(function (r) {
      var d = (r.status === 200 && r.data) ? r.data : null;
      accState.coupons = d ? (d.coupons || []) : [];
      setText('accTotal', d ? d.count : '—');
      setText('accAvail', d ? d.availableCount : '—');
      setText('accPending', d ? (d.pendingCount || 0) : '—');
      setText('accUsed', d ? d.usedCount : '—');
      renderAccountCoupons();
    });

    api('GET', '/api/order/list?page=1&size=1').then(function (r) {
      setText('accOrders', (r.status === 200 && r.data) ? r.data.total : '—');
    });
  }

  function setText(id, value) {
    var el = $(id);
    if (el) el.textContent = value;
  }

  function renderAccountGuest() {
    var box = $('accUser');
    if (box) {
      box.innerHTML = '<div class="empty">' +
        '<svg viewBox="0 0 24 24"><path d="M12 12a5 5 0 1 0 0-10 5 5 0 0 0 0 10Zm0 2c-4.4 0-8 2.2-8 5v1h16v-1c0-2.8-3.6-5-8-5Z"/></svg>' +
        '登录后查看账号信息与优惠券<br><br>' +
        '<button class="btn btn-primary" id="btnAccLogin">去登录</button></div>';
      var b = $('btnAccLogin');
      if (b) b.addEventListener('click', openAuth);
    }
    var c = $('accCoupons');
    if (c) c.innerHTML = '<div class="empty">登录后查看我的优惠券</div>';
    setText('accOrders', '—');
    setText('accTotal', '—');
    setText('accAvail', '—');
    setText('accPending', '—');
    setText('accUsed', '—');
  }

  function renderAccountUser(u) {
    var box = $('accUser');
    if (!box) return;
    if (!u) {
      box.innerHTML = '<div class="empty">账号信息加载失败，请稍后刷新</div>';
      return;
    }
    var display = u.name || u.username || '用户';
    var initial = String(display).slice(0, 1).toUpperCase();
    var created = u.createTime ? String(u.createTime).replace('T', ' ').slice(0, 16) : '—';

    box.innerHTML =
      '<div class="acc-card">' +
      '  <div class="acc-avatar">' + esc(initial) + '</div>' +
      '  <div class="acc-info">' +
      '    <h2>' + esc(display) + '</h2>' +
      '    <div class="row">' +
      '      <span>用户名 <b>' + esc(u.username || '—') + '</b></span>' +
      '      <span>手机号 <b>' + esc(u.phone || '未填写') + '</b></span>' +
      '      <span>注册时间 <b>' + esc(created) + '</b></span>' +
      '    </div>' +
      '  </div>' +
      '</div>';
  }

  function renderAccountCoupons() {
    var box = $('accCoupons');
    if (!box) return;

    if (!state.token || !state.uid) {
      box.innerHTML = '<div class="empty">登录后查看我的优惠券</div>';
      return;
    }

    var list = accState.coupons.filter(function (c) {
      if (accState.tab === 'all') return true;
      return String(c.state).toLowerCase() === accState.tab;
    });

    if (!list.length) {
      var tip = accState.tab === 'all'
        ? '还没有优惠券，去「优惠活动」领一张吧'
        : '这个分类下暂时没有券';
      box.innerHTML = '<div class="empty">' + tip +
        '<br><br><a class="btn btn-primary" href="coupon.html">去领券</a></div>';
      return;
    }

    box.innerHTML = '<div class="my-coupons">' + list.map(function (c) {
      var st = String(c.state).toLowerCase();
      var label = ACC_STATE_LABEL[st] || '未知';

      var meta = '有效期至 ' + esc(c.endDate || '—');
      var action = '';

      if (st === 'pending') {
        // 券是花钱买的：没付款就还不能用，这里直接给支付入口
        meta += '<br>券价 ¥' + esc(c.price) + '，付款后才能使用';
        action = '<button class="btn-pay-sm" data-pay-coupon="' + esc(c.couponNo) +
          '" data-amt="' + esc(c.price) + '">去支付</button>';
      } else if (st === 'used') {
        if (c.useTime) meta += '<br>使用于 ' + esc(String(c.useTime).replace('T', ' ').slice(0, 16));
        if (c.orderNo) meta += '　订单 ' + esc(c.orderNo);
      }

      return '<article class="mc ' + esc(st) + '">' +
        '<div class="l">' +
        '  <div class="amt"><small>¥</small>' + esc(c.discountAmount) + '</div>' +
        '  <div class="thr">满 ' + esc(c.threshold) + ' 可用</div>' +
        '</div>' +
        '<div class="r">' +
        '  <h4>' + esc(c.title || '优惠券') + '</h4>' +
        '  <div class="meta">' + meta + '</div>' +
             action +
        '</div>' +
        '<span class="state">' + label + '</span>' +
        '</article>';
    }).join('') + '</div>';
  }

  // ================= 首页服务区块 =================
  //
  // 为什么放在 site.js 里而不是 index.html 的内联脚本：
  // 内联脚本依赖「site.js 里的 pageInit 调用」正好发生在它定义之后，
  // 顺序稍有差错就整块不渲染（页面上只剩 3 个骨架屏，还以为是数据问题）。
  // 收进 site.js 后由同一条初始化链路驱动，不存在时序竞态。
  // 首页只摆 4 个「招牌服务」，剩下的交给独立的服务页。
  // 之前试过在首页原地展开全部 10 个，页面被拉到两三屏，用户根本翻不到底，
  // 反而什么都看不到 —— 首页该有的样子是「短」，不是「全」。
  var HOME_SIZE = 4;
  var CATEGORY_TEXT = {
    wash: '洗护',
    beauty: '美容',
    care: '护理',
    health: '保健'
  };

  function renderHomeServices(list) {
    var grid = $('homeSvcGrid');
    if (!grid) return;
    var tip = $('homeSvcTip');
    grid.setAttribute('aria-busy', 'false');
    if (state.catalogLoadFailed) {
      tip.textContent = '服务暂不可用';
      grid.innerHTML = '<div class="loading">暂时无法读取服务项目，请刷新页面重试。</div>';
      return;
    }
    var services = list.filter(function (service) { return Number(service.durationMinutes) > 0; });
    var featured = services.filter(function (service) { return service.category === 'service' || service.category === 'wash'; });
    var other = services.filter(function (service) { return featured.indexOf(service) === -1; });
    var preview = featured.concat(other).slice(0, HOME_SIZE);
    tip.textContent = '共 ' + services.length + ' 项可预约服务';
    renderInto(grid, preview);
  }

  // ================= 初始化 =================
  function markNav() {
    Array.prototype.forEach.call(document.querySelectorAll('.nav-links a[data-nav]'), function (a) {
      if (a.getAttribute('data-nav') === PAGE) a.classList.add('active');
    });
  }

  // 自愈：老版本缓存里可能只有 token 没有 userId，这里补出来；
  // 连 token 都解析不出 userId 的，说明缓存已经不可用，直接清掉当未登录处理。
  (function healAuth() {
    if (!state.token) return;
    if (!state.uid) {
      state.uid = uidFromToken(state.token);
      if (state.uid) localStorage.setItem(LS.uid, state.uid);
    }
    if (!state.uid) clearAuth();
  })();

  if (PAGE === 'auth') {
    if (state.token) {
      location.replace(authDestination);
      return;
    }
    mountAuth($('authPagePane'), true);
    $('authBack').href = authDestination;
    $('authBack').lastChild.textContent = authDestination === AUTH_PAGES.home ? ' 返回预约首页' : ' 返回上一页';
    return;
  }

  injectOverlays();
  markNav();
  renderAuth();

  // 全局点击代理：服务卡片上的「立即预约」、券上的「立即领取」、订单上的「查看详情」
  document.addEventListener('click', function (e) {
    var btn = e.target.closest('[data-book]');
    if (btn) openBook(btn.getAttribute('data-book'));
    var grab = e.target.closest('[data-grab]');
    if (grab && !grab.disabled) grabCoupon(grab.getAttribute('data-grab'));
    var detail = e.target.closest('[data-order]');
    if (detail) openOrderDetail(detail.getAttribute('data-order'));
    var pay = e.target.closest('[data-pay]');
    if (pay && !pay.disabled) {
      openPay(pay.getAttribute('data-pay'), pay.getAttribute('data-no'), pay.getAttribute('data-amt'));
    }
    var cancel = e.target.closest('[data-cancel]');
    if (cancel) {
      openCancel(cancel.getAttribute('data-cancel'), cancel.getAttribute('data-no'));
      return;
    }
    var refund = e.target.closest('[data-refund]');
    if (refund) {
      openRefund(refund.getAttribute('data-refund'), refund.getAttribute('data-no'));
      return;
    }
    var payCoupon = e.target.closest('[data-pay-coupon]');
    if (payCoupon) {
      openCouponPay(payCoupon.getAttribute('data-pay-coupon'), payCoupon.getAttribute('data-amt'));
    }
  });

  loadServices().then(function (list) {
    if (PAGE === 'home') renderHomeServices(list);
    // 页面自己的渲染逻辑（若声明了 pageInit）
    if (typeof window.pageInit === 'function') {
      window.pageInit(list);
    }
  });

  loadCouponList();

  if (PAGE === 'orders') {
    loadOrders();
    var reload = $('btnReloadOrders');
    if (reload) reload.addEventListener('click', loadOrders);
  }

  if (PAGE === 'account') {
    loadAccount();
    var accTabs = $('accTabs');
    if (accTabs) {
      accTabs.addEventListener('click', function (e) {
        var btn = e.target.closest('button[data-tab]');
        if (!btn) return;
        accState.tab = btn.getAttribute('data-tab');
        Array.prototype.forEach.call(accTabs.querySelectorAll('button'), function (x) {
          x.classList.toggle('on', x === btn);
        });
        renderAccountCoupons();
      });
    }
  }

  // 暴露给页面按需使用
  window.Site = {
    CATEGORY_TEXT: CATEGORY_TEXT,
    api: api,
    toast: toast,
    openBook: openBook,
    loadOrders: loadOrders,
    loadServices: loadServices,
    renderInto: renderInto,
    state: state,
    errText: errText
  };
})();
