(function () {
    'use strict';
    const params = new URLSearchParams(location.search);
    const msg = document.getElementById('msg');

    function render() {
        if (params.get('error')) {
            // 'db' means the servlet could not reach the database.
            msg.textContent = params.get('error') === 'db'
                ? I18N.t('reset_err_db')
                : I18N.t('reset_err_empty');
            msg.classList.remove('msg--success');
        } else if (params.get('sent')) {
            // Generic message: never reveals whether the account exists.
            msg.textContent = I18N.t('reset_sent');
            msg.classList.add('msg--success');
        }
    }

    render();
    document.addEventListener('langchange', render);
})();
