(function () {
    'use strict';
    const params = new URLSearchParams(location.search);
    const msg = document.getElementById('msg');
    let focused = false;

    function render() {
        if (params.get('error')) {
            // 'db' means the servlet could not reach the database; do not blame the password.
            msg.textContent = params.get('error') === 'db'
                ? I18N.t('msg_service_unavailable')
                : I18N.t('msg_bad_credentials');
            msg.classList.remove('msg--success');

            const user = params.get('user');
            if (user) {
                document.getElementById('u').value = user;
                if (!focused) { document.getElementById('p').focus(); focused = true; }
            }
        } else if (params.get('registered')) {
            msg.textContent = I18N.t('msg_registered_ok');
            msg.classList.add('msg--success');
        } else if (params.get('reset')) {
            msg.textContent = I18N.t('msg_reset_ok');
            msg.classList.add('msg--success');
        } else if (params.get('auth')) {
            // Redirected here by AuthFilter (missing session) or SessionAgeFilter
            // (absolute session-age cap reached).
            msg.textContent = params.get('auth') === 'expired'
                ? I18N.t('msg_auth_expired')
                : I18N.t('msg_auth_required');
            msg.classList.remove('msg--success');
        }
    }

    render();
    document.addEventListener('langchange', render);
})();
