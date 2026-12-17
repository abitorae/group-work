/* ============================================================
   校园图书馆 / Campus Library — bilingual UI strings (zh-CN / en)
   Plain JS, no dependencies, no build step.

   Usage:
     - Elements carry data-i18n="key" and get their textContent
       swapped when the language changes.
     - Elements may carry data-i18n-attr="attr:key,attr2:key2"
       to translate attributes (e.g. an aria-label).
     - Dynamic text that is derived from URL params re-renders on
       the document-level "langchange" event, e.g.
         document.addEventListener('langchange', render);
         I18N.t('msg_bad_credentials')

   The choice is persisted in localStorage ('zw-lang'). With no
   stored choice, the primary browser language decides: a zh
   locale renders Chinese, anything else renders English. Chinese
   is always the primary string set and is used as a fallback.
   ============================================================ */
(function (window, document) {
    'use strict';

    var STORAGE_KEY = 'zw-lang';
    var SUPPORTED = { zh: true, en: true };

    var STRINGS = {
        /* ---------------- Chinese (primary) ---------------- */
        zh: {
            /* shared */
            skip: '跳到主要内容',
            brand: '校园图书馆',
            lang_group: '语言 / Language',
            nav_staff: '读者登录',
            nav_signed_in: '已登录',
            nav_notice: '页面提示',

            /* login (index.html) */
            title_login: '登录 · 校园图书馆',
            login_kicker: '校园图书馆 · 读者服务',
            login_hero_title: '欢迎回到校园图书馆',
            login_hero_lead: '面向师生的图书馆服务门户。请使用读者账户登录，查询馆藏、管理借阅与续借。',
            catalogue_label: '馆藏目录',
            brand_cn: '校园图书馆',
            mission: '为师生读者服务的图书馆门户',
            dept: '读者服务 · 借阅与归还',
            spec_pw_label: '密码长度',
            spec_pw_value: '≥ 8 字符',
            spec_rules_label: '校验规则',
            spec_rules_value: '2 条',
            login_card_kicker: '读者登录',
            login_title: '登录',
            label_username: '用户名',
            label_password: '密码',
            btn_login: '登录',
            noscript_login: '本页面需要启用 JavaScript 才能显示登录提示信息。',
            footer_no_account: '还没有账户？',
            footer_go_register: '去注册',
            msg_bad_credentials: '用户名或密码错误',
            msg_service_unavailable: '服务暂时不可用，请稍后再试',
            msg_registered_ok: '注册成功，请登录',
            msg_auth_required: '请先登录后再访问该页面',

            /* register (register.html) */
            title_register: '注册 · 校园图书馆',
            register_kicker: '校园图书馆 · 读者登记',
            register_hero_title: '成为校园图书馆的读者',
            register_hero_lead: '创建读者账户，即可查询馆藏、借阅图书与办理续借。密码至少 8 个字符，且不能是常见弱密码。',
            register_card_kicker: '读者登记 / Reader Registration',
            register_title: '创建账户',
            label_confirm: '确认密码',
            rule_length: '长度至少为 8 个字符',
            rule_common: '不能是常见弱密码',
            toggle_show_password: '显示密码',
            toggle_hide_password: '隐藏密码',
            mismatch: '两次输入的密码不一致！',
            btn_register: '注册',
            footer_have_account: '已有账号？',
            footer_go_login: '去登录',
            reg_err_dup: '该用户名已被注册',
            reg_err_empty: '用户名和密码不能为空',
            reg_err_invalid: '用户名不能超过 64 个字符',
            reg_err_weak: '密码至少需要 8 个字符，且不能是常见弱密码',
            reg_err_breached: '该密码属于常见弱密码，已被禁用，请更换一个',
            reg_err_match: '两次输入的密码不一致！',
            reg_err_db: '服务暂时不可用，请稍后再试',

            /* home (home.html) */
            title_home: '主页 · 校园图书馆',
            home_kicker: '校园图书馆 · 读者主页',
            home_welcome: '登录成功',
            home_welcome_user: '登录成功，欢迎 {user}',
            home_lead: '您的图书馆服务主页：馆藏检索、我的借阅与活动公告。',
            btn_logout: '退出登录',
            card_search_title: '馆藏检索',
            card_search_desc: '按书名、著者、主题或索书号检索馆藏。',
            card_loans_title: '我的借阅',
            card_loans_desc: '查看当前借阅与到期日期，在线办理续借。',
            card_stats_title: '活动与公告',
            card_stats_desc: '图书馆讲座、展览与开放时间的最新通知。',
            home_search_label: '检索词',
            home_search_placeholder: '书名、著者、主题或索书号',
            home_search_btn: '检索',
            home_search_empty: '未找到匹配的馆藏',
            home_loans_empty: '当前没有借阅',
            home_due: '到期',
            home_available: '可借',
            home_events_empty: '暂无活动公告',
            home_borrow: '借阅',
            home_unavailable: '不可借',
            home_return: '归还',
            home_renew: '续借',
            home_overdue: '已逾期',
            loan_ok_checkout: '借阅成功',
            loan_ok_return: '归还成功',
            loan_ok_renew: '续借成功',
            loan_err_already_active: '您已借阅该书',
            loan_err_no_availability: '该书暂无可借副本',
            loan_err_not_found: '未找到该馆藏',
            loan_err_not_on_loan: '您没有在借该书',
            loan_err_overdue: '该书已逾期，无法续借',
            loan_err_already_renewed: '该书已续借过一次',
            loan_err_invalid: '无效的请求',
            /* holds / waitlist (roadmap item 6) */
            hold_btn: '预约',
            hold_release: '取消预约',
            hold_ok: '预约成功',
            hold_ok_release: '已取消预约',
            hold_err_already_holding: '您已预约该书',
            hold_err_queue_full: '预约队列已满',
            hold_err_not_holding: '您未预约该书',
            /* book detail (roadmap item 7) */
            title_book: '馆藏详情 · 校园图书馆',
            book_kicker: '馆藏详情',
            book_home: '读者主页',
            book_cover: '封面',
            book_author_label: '著者',
            book_isbn_label: 'ISBN',
            book_edition_label: '版本',
            book_call_label: '索书号',
            book_genre_label: '主题',
            book_availability_label: '馆藏',
            book_holds_label: '预约人数',
            book_borrow: '借阅',
            book_signin_to_borrow: '登录后借阅',
            book_related_title: '相关馆藏',
            book_related_empty: '暂无相关馆藏',
            book_not_found: '未找到该馆藏',
            book_back: '返回主页',
            /* pagination + facets (roadmap item 8) */
            page_prev: '上一页',
            page_next: '下一页',
            facet_genre: '主题',
            facet_author: '著者',
            facet_all: '全部',
            facet_available: '仅看可借',
            facet_apply: '筛选',
            /* ISBN lookup (roadmap item 9) */
            isbn_label: 'ISBN 检索',
            isbn_placeholder: '输入 ISBN-13',
            isbn_btn: 'ISBN 检索',
            isbn_invalid: 'ISBN 无效',
            isbn_not_found: '该 ISBN 不在馆藏中',
            isbn_searched_label: '检索的 ISBN：',
            /* event RSVP (roadmap item 10) */
            rsvp_btn: '报名',
            rsvp_cancel: '取消报名',
            rsvp_ok: '报名成功',
            rsvp_ok_cancel: '已取消报名',
            rsvp_registered: '已报名',
            rsvp_open: '开放报名',
            rsvp_err_full: '名额已满',
            rsvp_err_not_found: '未找到该活动',
            rsvp_err_already: '您已报名该活动',
            rsvp_err_not_rsvp: '您未报名该活动',
            /* error (error.html) */
            title_error: '出错了 :-(',
            error_kicker: '校园图书馆 · 馆藏卡片',
            error_hero_title: '这条记录不在馆藏中',
            error_hero_lead: '这个地址没有内容，或者服务暂时不可用。',
            error_card_label: '馆藏卡片',
            error_record_name: '未找到记录',
            error_mission: '这个索书号下没有对应的馆藏记录，或资料已暂时下架。',
            spec_error_label: '错误码',
            spec_advice_label: '建议',
            spec_advice_value: '稍后重试',
            error_card_kicker: '页面提示',
            error_title: '出错了',
            error_copy: '请求的页面不存在，或服务暂时不可用。',
            btn_back: '返回登录页',

            /* ===== password reset (roadmap item 5) ===== */
            title_reset: '重置密码 · 校园图书馆',
            reset_kicker: '校园图书馆 · 密码重置',
            reset_hero_title: '重置您的密码',
            reset_hero_lead: '输入注册时使用的用户名或邮箱，我们会向您的邮箱发送一条重置链接。',
            reset_card_kicker: '密码重置',
            reset_title: '找回密码',
            label_identifier: '用户名或邮箱',
            btn_reset_request: '发送重置链接',
            reset_sent: '如果该账户存在，我们已发送重置链接。请检查邮箱。',
            reset_err_empty: '请输入用户名或邮箱',
            reset_err_db: '服务暂时不可用，请稍后再试',
            footer_forgot: '忘记密码？',
            footer_back_login: '返回登录',
            label_email: '邮箱（用于找回密码）',
            reg_err_email: '邮箱格式不正确',
            title_reset_confirm: '设置新密码 · 校园图书馆',
            reset_confirm_kicker: '校园图书馆 · 设置新密码',
            reset_confirm_hero_title: '设置新密码',
            reset_confirm_hero_lead: '密码至少 8 个字符，且不能是常见弱密码。此链接只能使用一次。',
            reset_confirm_card_kicker: '新密码',
            reset_confirm_title: '重置密码',
            label_new_password: '新密码',
            btn_reset_confirm: '保存新密码',
            reset_err_invalid: '重置链接无效或已过期',
            reset_err_weak: '密码至少需要 8 个字符，且不能是常见弱密码',
            reset_err_breached: '该密码属于常见弱密码，已被禁用，请更换一个',
            reset_err_match: '两次输入的密码不一致！',
            msg_reset_ok: '密码已重置，请使用新密码登录'
        },

        /* ---------------- English (alternate) ---------------- */
        en: {
            /* shared */
            skip: 'Skip to main content',
            brand: 'Campus Library',
            lang_group: 'Language',
            nav_staff: 'Reader Sign-in',
            nav_signed_in: 'Signed in',
            nav_notice: 'Page notice',

            /* login (index.html) */
            title_login: 'Sign in · Campus Library',
            login_kicker: 'Campus Library · Reader Services',
            login_hero_title: 'Welcome back to Campus Library',
            login_hero_lead: "The library's service portal for faculty and students. Sign in with your reader account to search the collection, manage loans and renewals.",
            catalogue_label: 'Catalogue',
            brand_cn: 'Campus Library',
            mission: 'A library portal for faculty and students',
            dept: 'Reader Services · Loans & Returns',
            spec_pw_label: 'Password length',
            spec_pw_value: '≥ 8 chars',
            spec_rules_label: 'Validation rules',
            spec_rules_value: '2 checks',
            login_card_kicker: 'Reader Sign-in',
            login_title: 'Sign in',
            label_username: 'Username',
            label_password: 'Password',
            btn_login: 'Sign in',
            noscript_login: 'This page requires JavaScript to display sign-in messages.',
            footer_no_account: "Don't have an account?",
            footer_go_register: 'Create one',
            msg_bad_credentials: 'Wrong username or password',
            msg_service_unavailable: 'Service temporarily unavailable. Please try again later.',
            msg_registered_ok: 'Registration successful. Please sign in.',
            msg_auth_required: 'Please sign in to access this page',

            /* register (register.html) */
            title_register: 'Register · Campus Library',
            register_kicker: 'Campus Library · Reader Registration',
            register_hero_title: 'Become a Campus Library reader',
            register_hero_lead: 'Create a reader account to search the collection, borrow books and renew loans. Passwords must be at least 8 characters and not a commonly used weak password.',
            register_card_kicker: 'Reader Registration',
            register_title: 'Create account',
            label_confirm: 'Confirm password',
            rule_length: 'At least 8 characters',
            rule_common: 'Not a commonly used weak password',
            toggle_show_password: 'Show password',
            toggle_hide_password: 'Hide password',
            mismatch: 'Passwords do not match!',
            btn_register: 'Register',
            footer_have_account: 'Already have an account?',
            footer_go_login: 'Sign in',
            reg_err_dup: 'This username is already taken',
            reg_err_empty: 'Username and password cannot be empty',
            reg_err_invalid: 'Username cannot exceed 64 characters',
            reg_err_weak: 'Password must be at least 8 characters and not be a commonly used weak password',
            reg_err_breached: 'This password is on a list of commonly breached passwords and has been rejected; please choose another',
            reg_err_match: 'Passwords do not match!',
            reg_err_db: 'Service temporarily unavailable. Please try again later.',

            /* home (home.html) */
            title_home: 'Home · Campus Library',
            home_kicker: 'Campus Library · Reader Home',
            home_welcome: 'Signed in successfully',
            home_welcome_user: 'Welcome, {user}',
            home_lead: 'Your library home: collection search, your loans, and events & notices.',
            btn_logout: 'Sign out',
            card_search_title: 'Search the collection',
            card_search_desc: 'Find holdings by title, author, subject, or call number.',
            card_loans_title: 'My Loans',
            card_loans_desc: 'See your current loans and due dates, and renew online.',
            card_stats_title: 'Events & Notices',
            card_stats_desc: 'Lectures, exhibitions and opening-hours notices from the library.',
            home_search_label: 'Search term',
            home_search_placeholder: 'Title, author, subject or call number',
            home_search_btn: 'Search',
            home_search_empty: 'No matching holdings',
            home_loans_empty: 'No active loans',
            home_due: 'Due',
            home_available: 'Available',
            home_events_empty: 'No upcoming events',
            home_borrow: 'Borrow',
            home_unavailable: 'Unavailable',
            home_return: 'Return',
            home_renew: 'Renew',
            home_overdue: 'Overdue',
            loan_ok_checkout: 'Borrowed successfully',
            loan_ok_return: 'Returned successfully',
            loan_ok_renew: 'Renewed successfully',
            loan_err_already_active: 'You already have this title on loan',
            loan_err_no_availability: 'No copies of this title are available',
            loan_err_not_found: 'Holding not found',
            loan_err_not_on_loan: 'You do not have this title on loan',
            loan_err_overdue: 'This title is overdue and cannot be renewed',
            loan_err_already_renewed: 'This title has already been renewed',
            loan_err_invalid: 'Invalid request',

            /* holds / waitlist (roadmap item 6) */
            hold_btn: 'Place hold',
            hold_release: 'Cancel hold',
            hold_ok: 'Hold placed',
            hold_ok_release: 'Hold cancelled',
            hold_err_already_holding: 'You already have a hold on this title',
            hold_err_queue_full: 'The hold queue is full',
            hold_err_not_holding: 'You do not have a hold on this title',
            /* book detail (roadmap item 7) */
            title_book: 'Book details · Campus Library',
            book_kicker: 'Book details',
            book_home: 'Reader home',
            book_cover: 'Cover',
            book_author_label: 'Author',
            book_isbn_label: 'ISBN',
            book_edition_label: 'Edition',
            book_call_label: 'Call number',
            book_genre_label: 'Subject',
            book_availability_label: 'Holdings',
            book_holds_label: 'Holds',
            book_borrow: 'Borrow',
            book_signin_to_borrow: 'Sign in to borrow',
            book_related_title: 'Related titles',
            book_related_empty: 'No related titles',
            book_not_found: 'This holding was not found',
            book_back: 'Back to home',
            /* pagination + facets (roadmap item 8) */
            page_prev: 'Previous',
            page_next: 'Next',
            facet_genre: 'Subject',
            facet_author: 'Author',
            facet_all: 'All',
            facet_available: 'Available only',
            facet_apply: 'Filter',
            /* ISBN lookup (roadmap item 9) */
            isbn_label: 'ISBN search',
            isbn_placeholder: 'Enter ISBN-13',
            isbn_btn: 'Search ISBN',
            isbn_invalid: 'Invalid ISBN',
            isbn_not_found: 'This ISBN is not in the catalogue',
            isbn_searched_label: 'Searched ISBN:',
            /* event RSVP (roadmap item 10) */
            rsvp_btn: 'Register',
            rsvp_cancel: 'Cancel registration',
            rsvp_ok: 'Registered',
            rsvp_ok_cancel: 'Registration cancelled',
            rsvp_registered: 'Registered',
            rsvp_open: 'Open registration',
            rsvp_err_full: 'No places left',
            rsvp_err_not_found: 'Event not found',
            rsvp_err_already: 'You are already registered for this event',
            rsvp_err_not_rsvp: 'You are not registered for this event',

            /* error (error.html) */
            title_error: 'Oops :-(',
            error_kicker: 'Campus Library · Catalogue Card',
            error_hero_title: 'This record is not in the collection',
            error_hero_lead: 'There is nothing at this address, or the service is temporarily unavailable.',
            error_card_label: 'Catalogue Card',
            error_record_name: 'No Record Found',
            error_mission: 'There is no record under this call number, or the item has been withdrawn.',
            spec_error_label: 'Error code',
            spec_advice_label: 'Advice',
            spec_advice_value: 'Try again later',
            error_card_kicker: 'Page notice',
            error_title: 'Something went wrong',
            error_copy: 'The requested page does not exist, or the service is temporarily unavailable.',
            btn_back: 'Back to sign in',

            /* ===== password reset (roadmap item 5) ===== */
            title_reset: 'Reset password · Campus Library',
            reset_kicker: 'Campus Library · Password Reset',
            reset_hero_title: 'Reset your password',
            reset_hero_lead: 'Enter the username or email you registered with and we will send a reset link to your inbox.',
            reset_card_kicker: 'Password Reset',
            reset_title: 'Recover password',
            label_identifier: 'Username or email',
            btn_reset_request: 'Send reset link',
            reset_sent: 'If that account exists, a reset link has been sent. Please check your inbox.',
            reset_err_empty: 'Please enter a username or email',
            reset_err_db: 'Service temporarily unavailable. Please try again later.',
            footer_forgot: 'Forgot password?',
            footer_back_login: 'Back to sign in',
            label_email: 'Email (for password recovery)',
            reg_err_email: 'That email address is not valid',
            title_reset_confirm: 'Set a new password · Campus Library',
            reset_confirm_kicker: 'Campus Library · Set a new password',
            reset_confirm_hero_title: 'Set a new password',
            reset_confirm_hero_lead: 'Passwords must be at least 8 characters and not a commonly used weak password. This link can be used only once.',
            reset_confirm_card_kicker: 'New password',
            reset_confirm_title: 'Reset password',
            label_new_password: 'New password',
            btn_reset_confirm: 'Save new password',
            reset_err_invalid: 'This reset link is invalid or has expired',
            reset_err_weak: 'Password must be at least 8 characters and not be a commonly used weak password',
            reset_err_breached: 'This password is on a list of commonly breached passwords and has been rejected; please choose another',
            reset_err_match: 'Passwords do not match!',
            msg_reset_ok: 'Password reset. Please sign in with your new password'
        }
    };

    var current = detectLang();

    function detectLang() {
        var saved = null;
        try { saved = window.localStorage.getItem(STORAGE_KEY); } catch (e) { /* private mode */ }
        if (saved && SUPPORTED[saved]) { return saved; }

        // Default to the primary browser language: zh -> Chinese, else English.
        var primary = '';
        if (window.navigator) {
            if (window.navigator.languages && window.navigator.languages.length) {
                primary = window.navigator.languages[0] || '';
            } else {
                primary = window.navigator.language || '';
            }
        }
        return /^zh\b/i.test(primary) ? 'zh' : 'en';
    }

    function has(table, key) {
        return !!table && Object.prototype.hasOwnProperty.call(table, key);
    }

    function t(key) {
        var table = STRINGS[current] || STRINGS.zh;
        if (has(table, key)) { return table[key]; }
        if (has(STRINGS.zh, key)) { return STRINGS.zh[key]; }
        return '';
    }

    function translateAttributes(root) {
        var nodes = root.querySelectorAll('[data-i18n-attr]');
        for (var i = 0; i < nodes.length; i++) {
            var el = nodes[i];
            var spec = el.getAttribute('data-i18n-attr') || '';
            var pairs = spec.split(',');
            for (var j = 0; j < pairs.length; j++) {
                var idx = pairs[j].indexOf(':');
                if (idx < 0) { continue; }
                var attr = pairs[j].slice(0, idx).trim();
                var key = pairs[j].slice(idx + 1).trim();
                var val = t(key);
                if (attr && val) { el.setAttribute(attr, val); }
            }
        }
    }

    function syncToggleState(root) {
        var btns = root.querySelectorAll('[data-lang-toggle]');
        for (var i = 0; i < btns.length; i++) {
            var on = btns[i].getAttribute('data-lang-toggle') === current;
            btns[i].setAttribute('aria-pressed', on ? 'true' : 'false');
            // Two separate language buttons: also mark the active one as current
            // for assistive tech (kept alongside aria-pressed, which still flips).
            if (on) { btns[i].setAttribute('aria-current', 'true'); }
            else { btns[i].removeAttribute('aria-current'); }
        }
    }

    function apply() {
        var root = document;

        // Swap every text-bearing element.
        var nodes = root.querySelectorAll('[data-i18n]');
        for (var i = 0; i < nodes.length; i++) {
            var key = nodes[i].getAttribute('data-i18n');
            var val = t(key);
            if (val !== '') { nodes[i].textContent = val; }
        }

        translateAttributes(root);
        syncToggleState(root);

        // Reflect the active language on <html> for CSS + assistive tech.
        document.documentElement.lang = current === 'en' ? 'en' : 'zh-CN';
        document.documentElement.setAttribute('data-lang', current);

        // Let page scripts re-render param-driven text in the new language.
        var evt;
        try {
            evt = new CustomEvent('langchange', { detail: { lang: current } });
        } catch (e) {
            evt = document.createEvent('CustomEvent');
            evt.initCustomEvent('langchange', false, false, { lang: current });
        }
        document.dispatchEvent(evt);
    }

    function setLang(lang) {
        if (!SUPPORTED[lang] || lang === current) {
            if (SUPPORTED[lang]) { apply(); }
            return;
        }
        current = lang;
        try { window.localStorage.setItem(STORAGE_KEY, lang); } catch (e) { /* private mode */ }
        document.documentElement.lang = current === 'en' ? 'en' : 'zh-CN';
        document.documentElement.setAttribute('data-lang', current);
        apply();
    }

    function toggleLang() {
        setLang(current === 'zh' ? 'en' : 'zh');
    }

    // Click handling for the nav 中文/EN switch (delegated so it works on every page).
    document.addEventListener('click', function (e) {
        var target = e.target;
        if (!target || !target.closest) { return; }
        var btn = target.closest('[data-lang-toggle]');
        if (!btn) { return; }
        setLang(btn.getAttribute('data-lang-toggle'));
    });

    window.I18N = {
        t: t,
        apply: apply,
        setLang: setLang,
        toggleLang: toggleLang,
        getLang: function () { return current; },
        strings: STRINGS
    };

    // The script sits at the end of <body>, but wait for full parsing in
    // case it is ever moved; <html lang> is set immediately either way.
    document.documentElement.lang = current === 'en' ? 'en' : 'zh-CN';
    document.documentElement.setAttribute('data-lang', current);
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', apply);
    } else {
        apply();
    }
})(window, document);
