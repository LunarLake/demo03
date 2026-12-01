(function () {
  'use strict';

  document.querySelectorAll('[data-password-toggle]').forEach((button) => {
    const input = document.getElementById(button.getAttribute('aria-controls'));
    const icon = button.querySelector('i');
    button.addEventListener('click', () => {
      const visible = input.type === 'password';
      input.type = visible ? 'text' : 'password';
      button.setAttribute('aria-pressed', String(visible));
      icon.classList.toggle('bi-eye', !visible);
      icon.classList.toggle('bi-eye-slash', visible);
    });
  });

  const confirmation = document.getElementById('passwordConfirmation');
  if (confirmation) {
    const password = document.getElementById('password');
    const checkConfirmation = () => {
      const mismatch = confirmation.value !== '' && confirmation.value !== password.value;
      confirmation.setCustomValidity(mismatch ? '两次输入的密码不一致！' : '');
    };
    password.addEventListener('input', checkConfirmation);
    confirmation.addEventListener('input', checkConfirmation);
    confirmation.form.addEventListener('submit', (event) => {
      checkConfirmation();
      if (!confirmation.reportValidity()) event.preventDefault();
    });
  }

  const refreshButton = document.getElementById('refreshCaptcha');
  if (refreshButton) {
    const captcha = document.getElementById('captcha');
    const image = refreshButton.querySelector('img');
    const refreshCaptcha = () => {
      captcha.value = '';
      const url = new URL(image.src);
      url.searchParams.set('v', Date.now());
      image.src = url.href;
    };
    refreshButton.addEventListener('click', refreshCaptcha);
    window.addEventListener('pageshow', (event) => {
      captcha.value = '';
      if (event.persisted) refreshCaptcha();
    });
  }

  const rememberUsername = document.getElementById('rememberUsername');
  if (rememberUsername) {
    const username = document.getElementById('username');
    const key = 'demo03.rememberedUsername';
    try {
      const storage = window.localStorage;
      const savedUsername = storage.getItem(key);
      if (savedUsername) {
        if (!username.value) username.value = savedUsername;
        rememberUsername.checked = true;
      }
      document.getElementById('rememberUsernameOption').hidden = false;
      const saveUsername = (value) => {
        try {
          if (value) storage.setItem(key, value);
          else storage.removeItem(key);
        } catch {
          // 浏览器可能禁止写入本地存储，登录仍可继续。
        }
      };
      rememberUsername.addEventListener('change', () => {
        if (!rememberUsername.checked) saveUsername('');
      });
      username.form.addEventListener('submit', () => {
        saveUsername(rememberUsername.checked ? username.value : '');
      });
    } catch {
      // 浏览器禁用本地存储时，隐藏记住用户名选项。
    }
  }
})();
