(function () {
    'use strict';

    const form = document.getElementById('register_form');
    const username = document.getElementById('username');
    const password = document.getElementById('password');
    const confirmInput = document.getElementById('confirm_password');
    const mismatch = document.getElementById('password_mismatch_notification');
    const submitBtn = form.querySelector('button[type="submit"]');

    // NIST 800-63B aligned: at least 8 characters, no composition rules. The
    // server is authoritative; this client bundle only mirrors the two visible
    // rules (length and non-common-password).
    const MIN_PASSWORD_LENGTH = 8;

    // Client-side subset of the server blocklist, checked case-insensitively.
    // The authoritative full list lives server-side in
    // src/main/resources/groupwork/auth/breached-passwords.txt.
    const COMMON_PASSWORDS = new Set([
        '123456', 'password', '12345678', 'qwerty', '123456789', '12345', '1234',
        '111111', '1234567', 'dragon', '123123', 'baseball', 'abc123', 'football',
        'monkey', 'letmein', 'shadow', 'master', '666666', 'qwertyuiop', '123321',
        '1234567890', 'michael', '654321', 'superman', '1qaz2wsx', '7777777',
        '121212', '000000', 'qazwsx', '123qwe', 'killer', 'trustno1', 'iloveyou',
        'password1', 'password123', 'admin', 'admin123', 'root', 'welcome',
        'passw0rd', 'p@ssw0rd', 'abcdef', '1q2w3e4r', 'qwerty123'
    ]);

    // 同时切换 invalid 样式与 aria-invalid 状态，保证屏幕阅读器能感知。
    function setInvalid(input, invalid) {
        input.classList.toggle('invalid', invalid);
        if (invalid) { input.setAttribute('aria-invalid', 'true'); }
        else { input.removeAttribute('aria-invalid'); }
    }

    const rules = {
        length_check:    v => v.length >= MIN_PASSWORD_LENGTH,
        common_check:    v => v !== '' && !COMMON_PASSWORDS.has(v.toLowerCase())
    };

    function checkStrength() {
        let allPassed = true;
        for (const [id, test] of Object.entries(rules)) {
            const passed = test(password.value);
            document.getElementById(id).classList.toggle('ok', passed);
            allPassed = allPassed && passed;
        }
        return allPassed;
    }

    function checkMatch(reportError) {
        const same = password.value === confirmInput.value;
        const show = reportError && confirmInput.value !== '' && !same;
        mismatch.hidden = !show;
        setInvalid(confirmInput, show);
        return same;
    }

    password.addEventListener('input', () => {
        const ok = checkStrength();
        if (password.classList.contains('invalid') && ok) { setInvalid(password, false); }
        if (confirmInput.value !== '') { checkMatch(true); }
    });

    confirmInput.addEventListener('input', () => {
        checkMatch(true);
    });

    form.addEventListener('submit', (e) => {
        username.value = username.value.trim();

        const nameOk = username.value !== '';
        setInvalid(username, !nameOk);

        const strengthOk = checkStrength();
        setInvalid(password, !strengthOk);
        const matchOk = checkMatch(true);

        if (!nameOk || !strengthOk || !matchOk) {
            e.preventDefault();
            if (!nameOk) { username.focus(); }
            else if (!strengthOk) { password.focus(); }
            else { confirmInput.focus(); }
            return;
        }

        submitBtn.disabled = true;
    });

    window.addEventListener('pageshow', () => { submitBtn.disabled = false; });

    // 密码框右侧的显示/隐藏切换（aria-label 随语言切换）
    const toggleButtons = document.querySelectorAll('.toggle-password');
    function updateToggleLabels() {
        toggleButtons.forEach((btn) => {
            const show = btn.getAttribute('aria-pressed') === 'true';
            btn.setAttribute('aria-label', show ? I18N.t('toggle_hide_password') : I18N.t('toggle_show_password'));
        });
    }
    toggleButtons.forEach((btn) => {
        btn.addEventListener('click', () => {
            const input = document.getElementById(btn.dataset.target);
            const start = input.selectionStart;
            const end = input.selectionEnd;
            const show = input.type === 'password';

            input.type = show ? 'text' : 'password';
            btn.classList.toggle('is-visible', show);
            btn.setAttribute('aria-pressed', String(show));
            btn.setAttribute('aria-label', show ? I18N.t('toggle_hide_password') : I18N.t('toggle_show_password'));

            // 点按钮会让输入框失焦，切完 type 把焦点和光标还回去
            input.focus();
            try {
                if (start !== null) { input.setSelectionRange(start, end); }
            } catch (e) { /* 个别浏览器不支持在 password 上设置选区 */ }
        });
    });

    // 服务端错误码 -> 双语消息（?error=dup|empty|invalid|weak|breached|match|db）
    const messageKeys = {
        dup:      'reg_err_dup',
        empty:    'reg_err_empty',
        invalid:  'reg_err_invalid',
        weak:     'reg_err_weak',
        breached: 'reg_err_breached',
        match:    'reg_err_match',
        email:    'reg_err_email',
        db:       'reg_err_db'
    };
    const params = new URLSearchParams(location.search);
    const code = params.get('error');
    const box = document.getElementById('server_message');
    let focused = false;

    function renderServerMessage() {
        if (code && messageKeys[code]) {
            box.textContent = I18N.t(messageKeys[code]);
            box.hidden = false;

            const typed = params.get('user');
            if (typed) { username.value = typed; }

            if (!focused) {
                const focusMap = { empty: username, invalid: username, dup: username,
                                   weak: password, breached: password, match: confirmInput };
                if (focusMap[code]) { focusMap[code].focus(); }
                focused = true;
            }

            if (code === 'dup' || code === 'invalid') { setInvalid(username, true); }
        }
    }

    renderServerMessage();
    updateToggleLabels();
    document.addEventListener('langchange', () => {
        renderServerMessage();
        updateToggleLabels();
    });
})();
