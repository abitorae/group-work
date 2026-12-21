(function () {
    'use strict';
    const params = new URLSearchParams(location.search);
    const msg = document.getElementById('msg');
    const token = document.getElementById('token');
    const password = document.getElementById('password');
    const confirmInput = document.getElementById('confirm_password');
    const form = document.querySelector('form');

    // The email link lands here as ?token=RAW; carry it into the POST body.
    token.value = params.get('token') || '';

    const messageKeys = {
        invalid:  'reset_err_invalid',
        weak:     'reset_err_weak',
        breached: 'reset_err_breached',
        match:    'reset_err_match',
        db:       'reset_err_db'
    };

    function render() {
        const code = params.get('error');
        if (code) {
            msg.textContent = I18N.t(messageKeys[code] || 'reset_err_invalid');
            msg.classList.remove('msg--success');
        } else if (!token.value) {
            // No token in the link: point the reader at the request page.
            msg.textContent = I18N.t('reset_err_invalid');
            msg.classList.remove('msg--success');
        }
    }

    form.addEventListener('submit', (e) => {
        if (password.value !== confirmInput.value) {
            e.preventDefault();
            msg.textContent = I18N.t('reset_err_match');
            msg.classList.remove('msg--success');
        }
    });

    render();
    document.addEventListener('langchange', render);
})();
