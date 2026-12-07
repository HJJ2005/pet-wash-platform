(() => {
  const log = document.getElementById("assistantLog");
  const input = document.getElementById("assistantMessage");
  const composer = document.getElementById("assistantComposer");
  const status = document.getElementById("assistantStatus");
  const login = document.getElementById("assistantLogin");
  const loginError = document.getElementById("assistantLoginError");
  const account = document.getElementById("assistantAccount");
  const reset = document.getElementById("assistantReset");
  const brandLink = document.querySelector(".assistant-page .site .logo");
  const websiteToken = localStorage.getItem("pw_token") || "";
  let token = websiteToken || sessionStorage.getItem("pw_assistant_token") || "";
  let conversation;
  let busy = false;
  let activeBookingForm = null;
  let pendingMessage = "";

  async function request(path, body) {
    const headers = {"Content-Type": "application/json"};
    if (token) headers.Authorization = `Bearer ${token}`;
    const response = await fetch(path, {method: "POST", headers, body: JSON.stringify(body)});
    const result = await response.json();
    if (!response.ok) {
      const detail = typeof result.detail === "string" ? result.detail : "请检查填写的信息。";
      throw Object.assign(new Error(detail), {status: response.status});
    }
    return result;
  }

  function node(tag, text, className) {
    const element = document.createElement(tag);
    if (text) element.textContent = text;
    if (className) element.className = className;
    return element;
  }

  function addMessage(text, user = false) {
    // 模型回复和目录字段都作为文本渲染，保留换行并避免 HTML 注入。
    const message = node("article", "", user ? "assistant-message is-user" : "assistant-message");
    message.append(node("p", text));
    log.append(message);
    log.scrollTop = log.scrollHeight;
    return message;
  }

  function closeBooking() {
    if (!activeBookingForm) return;
    activeBookingForm.remove();
    activeBookingForm = null;
  }

  function newConversation() {
    closeBooking();
    conversation = crypto.randomUUID();
    pendingMessage = "";
    log.replaceChildren();
    status.textContent = "";
    addMessage("你好，我是毛孩洗护助手。");
  }

  function showLogin(visible) {
    login.hidden = !visible;
    account.setAttribute("aria-expanded", String(visible));
    loginError.hidden = true;
    if (visible) login.elements.username.focus();
  }

  function setToken(value) {
    token = value;
    if (value && value !== websiteToken) sessionStorage.setItem("pw_assistant_token", value);
    else {
      sessionStorage.removeItem("pw_assistant_token");
      if (!value && websiteToken && localStorage.getItem("pw_token") === websiteToken) {
        for (const key of ["pw_token", "pw_user", "pw_uid"]) localStorage.removeItem(key);
      }
    }
    account.textContent = value ? "退出登录" : "登录";
  }

  function setBusy(value, label = "") {
    busy = value;
    status.textContent = label;
    composer.querySelector("button").disabled = value;
    account.disabled = value;
    reset.disabled = value;
    login.querySelector("button").disabled = value;
    for (const button of document.querySelectorAll("[data-question]")) button.disabled = value;
    if (activeBookingForm) activeBookingForm.querySelector("button").disabled = value;
  }

  function contactField(form, name, labelText, type, maxLength) {
    const label = node("label", labelText);
    const field = node("input");
    Object.assign(field, {name, type, maxLength, required: true});
    if (name === "contact_phone") {
      field.pattern = "1[3-9][0-9]{9}";
      field.inputMode = "tel";
      field.autocomplete = "tel";
    }
    label.append(field);
    form.append(label);
  }

  function renderBooking(message, preview) {
    closeBooking();
    const form = node("form", "", "assistant-confirm");
    activeBookingForm = form;
    const isHome = preview.service_type === 1;
    const price = Number(preview.item.price).toFixed(2);
    form.append(node("h2", "预约确认"));
    form.append(node("p", `${preview.item.name} · ${isHome ? "上门" : "到店"} · 标价 ¥${price}`));
    form.append(node("p", preview.appointment_time.replace("T", " ")));
    if (isHome && token) {
      contactField(form, "contact_name", "联系人", "text", 50);
      contactField(form, "contact_phone", "联系电话", "tel", 11);
      contactField(form, "address", "服务地址", "text", 200);
    }
    const button = node("button", token ? "确认并提交预约" : "登录后重新预约", "btn btn-primary");
    button.type = "submit";
    const errorBox = node("p", "", "assistant-error");
    errorBox.setAttribute("role", "alert");
    form.append(button, errorBox);
    message.append(form);
    form.addEventListener("submit", async (event) => {
      event.preventDefault();
      if (busy) return;
      if (!token) {
        showLogin(true);
        return;
      }
      errorBox.textContent = "";
      const contact = Object.fromEntries(new FormData(form));
      setBusy(true, "正在提交预约…");
      try {
        // 只有确认按钮调用写接口，聊天消息和模型都无法直接提交。
        const result = await request("/chat/booking/confirm", {
          conversation_id: conversation, booking_id: preview.id, ...contact,
        });
        closeBooking();
        addMessage(`预约已提交，订单号 ${result.orderNo}。\n应付 ¥${Number(result.amount).toFixed(2)}。`);
      } catch (error) {
        if (error.status === 401) {
          closeBooking();
          setToken("");
          newConversation();
          showLogin(true);
          addMessage("登录已失效，请重新登录后准备预约。");
        } else {
          errorBox.textContent = error.message || "提交失败，请稍后重试。";
        }
      } finally {
        setBusy(false);
      }
    });
  }

  function renderReply(result) {
    const message = addMessage(result.answer);
    if (result.services.length) {
      const services = node("ol", "", "assistant-services");
      for (const item of result.services) {
        const row = node("li");
        row.append(node("strong", item.name));
        row.append(node("span", [ `¥${Number(item.price).toFixed(2)}`,
          item.durationMinutes && `${item.durationMinutes} 分钟`, item.suitFor,
        ].filter(Boolean).join(" · ")));
        services.append(row);
      }
      message.append(services);
    }
    for (const source of result.sources) {
      const reference = node("details", "", "assistant-source");
      reference.append(node("summary", `${source.id} · ${source.title}`), node("p", source.text));
      message.append(reference);
    }
    if (result.intent === "booking") {
      if (result.booking) renderBooking(message, result.booking);
      else closeBooking();
    }
    log.scrollTop = log.scrollHeight;
  }

  async function send(text) {
    const message = text.trim();
    if (!message || busy) return;
    input.value = "";
    addMessage(message, true);
    setBusy(true, "正在查询…");
    try {
      renderReply(await request("/chat", {message, conversation_id: conversation}));
    } catch (error) {
      if (error.status === 401) {
        closeBooking();
        setToken("");
        pendingMessage = message;
        showLogin(true);
      }
      addMessage(error.message || "助手暂时不可用，请稍后重试。");
    } finally {
      setBusy(false);
    }
  }

  composer.addEventListener("submit", (event) => {
    event.preventDefault();
    void send(input.value);
  });
  reset.addEventListener("click", () => { newConversation(); input.focus(); });
  for (const button of document.querySelectorAll("[data-question]")) {
    button.addEventListener("click", () => void send(button.dataset.question));
  }
  account.addEventListener("click", () => {
    if (token) {
      setToken("");
      newConversation();
      showLogin(false);
    } else showLogin(login.hidden);
  });
  login.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (busy) return;
    const credentials = Object.fromEntries(new FormData(login));
    loginError.hidden = true;
    setBusy(true, "正在登录…");
    let replay = "";
    try {
      const result = await request("/auth/login", credentials);
      replay = pendingMessage;
      setToken(result.token);
      showLogin(false);
      newConversation();
      addMessage("登录成功。");
      input.focus();
    } catch (error) {
      loginError.textContent = error.message || "登录失败，请稍后重试。";
      loginError.hidden = false;
    } finally {
      login.elements.password.value = "";
      setBusy(false);
    }
    if (replay) void send(replay);
  });

  if (brandLink && document.referrer) {
    try {
      const previousPage = new URL(document.referrer);
      if (previousPage.origin === location.origin && previousPage.pathname !== "/assistant") {
        brandLink.href = previousPage.pathname + previousPage.search + previousPage.hash;
      }
    } catch {
      // Keep the home-page link when the referrer is not a valid URL.
    }
  }

  setToken(token);
  newConversation();
  window.addEventListener("resize", () => { log.scrollTop = log.scrollHeight; });
  fetch("/health").then((response) => response.json()).then((health) => {
    if (health.mode === "demo") document.getElementById("assistantMode").textContent = "演示环境";
  }).catch(() => {});
})();
