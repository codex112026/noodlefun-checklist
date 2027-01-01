(() => {
  "use strict";
  const time = document.querySelector("time");
  if (time) {
    time.textContent = new Date(time.dateTime).toLocaleString("zh-CN", {
      year:"numeric", month:"2-digit", day:"2-digit", hour:"2-digit", minute:"2-digit", hour12:false
    });
    return;
  }
  const $ = id => document.getElementById(id);
  const fields = Array.from({length: 4}, (_, i) => {
    const field = document.createElement("input");
    field.id = "d" + i;
    field.inputMode = "numeric";
    field.autocomplete = "off";
    field.setAttribute("aria-label", "第" + (i + 1) + "位取件码");
    field.placeholder = "·";
    $("digits").append(field);
    return field;
  });
  const button = $("submit");
  const code = $("code");
  code.type = "hidden";
  document.querySelector("label").htmlFor = "d0";
  function refresh() {
    code.value = fields.map(e => e.value).join("");
    button.disabled = !/^[0-9]{4}$/.test(code.value);
    button.textContent = "验证取件码";
    $("status").className = "hint";
    $("status").textContent = button.disabled ? "请填写完整的四位数字" : "可以取件了";
  }
  function fill(raw, i) {
    const digits = raw.normalize("NFKC").replace(/\D/g, "");
    if (digits.length === 4) i = 0;
    if (digits.length > 4 - i) {
      fields.forEach(e => e.value = "");
      refresh();
      $("status").textContent = "请仅粘贴四位取件码";
      fields[0].focus();
      return;
    }
    for (let j = 0; j < digits.length; j++) fields[i+j].value = digits[j];
    fields[Math.min(i+digits.length,3)].focus();
    refresh();
  }
  fields.forEach((field, i) => {
    field.onfocus = () => field.select();
    field.onclick = () => field.select();
    field.oninput = () => {
      const raw = field.value;
      field.value = "";
      fill(raw, i);
    };
    field.onpaste = event => {
      event.preventDefault();
      const raw = event.clipboardData?.getData("text");
      if (typeof raw !== "string") { $("status").textContent = "无法读取剪贴板，请手动输入四位取件码"; return; }
      const match = raw.match(/取件码[\s:：]*([0-9]{4})(?![0-9])/);
      fill(match ? match[1] : raw, i);
    };
    field.onkeydown = event => {
      if (event.key === "Backspace" && !field.value && i) {
        event.preventDefault();
        fields[i-1].value = "";
        fields[i-1].focus();
        refresh();
      }
      if (event.key === "ArrowLeft" && i) fields[i-1].focus();
      if (event.key === "ArrowRight" && i < 3) fields[i+1].focus();
    };
  });
  button.disabled = true;
  $("form").onsubmit = event => {
    if (button.disabled || !/^[0-9]{4}$/.test(code.value)) {
      event.preventDefault();
      return;
    }
    button.disabled = true;
    button.textContent = "正在验证…";
    $("status").textContent = "正在查询文件";
    fields.forEach(e => e.readOnly = true);
  };
  window.addEventListener("pageshow", event => {
    if (event.persisted) {
      fields.forEach(e => { e.readOnly = false; e.value = ""; });
      refresh();
    }
  });
})();
