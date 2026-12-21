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
            msg_auth_expired: '登录已过期，请重新登录',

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
            /* reading history (roadmap item 18) */
            history_title: '阅读历史 · 校园图书馆',
            history_kicker: '校园图书馆 · 阅读历史',
            history_heading: '已归还的借阅',
            history_lead: '按归还时间从新到旧，查看您已经归还的全部借阅记录。',
            history_empty: '暂无阅读历史',
            history_borrowed: '借出',
            history_returned: '归还',
            history_returned_badge: '已归还',
            /* profile (roadmap item 19) */
            profile_title: '个人资料 · 校园图书馆',
            profile_kicker: '校园图书馆 · 个人资料',
            profile_lead: '管理您的显示名称与联系邮箱。显示名称会用于主页问候语。',
            profile_card_kicker: '账户设置',
            profile_save_title: '更新资料',
            profile_display_name: '显示名称',
            profile_display_name_placeholder: '不超过 128 个字符',
            profile_email: '邮箱',
            profile_email_placeholder: 'reader@example.com',
            profile_save: '保存',
            profile_ok: '资料已保存',
            profile_err_name: '显示名称不能超过 128 个字符',
            profile_err_email: '邮箱格式不正确或超过 255 个字符',
            profile_err_csrf: '请求已失效，请重试',
            profile_err_db: '服务暂时不可用，请稍后再试',
            profile_summary_title: '账户信息',
            profile_username: '用户名',
            profile_role: '角色',
            profile_created: '注册时间',
            profile_last_login: '上次登录',
            profile_privacy: '个人资料仅您本人可见，读者编号始终取自登录会话。',
            /* notifications (roadmap item 11) */
            nav_profile: '个人资料',
            nav_history: '阅读历史',
            nav_notifications: '通知',
            notif_badge_aria: '通知（未读数量）',
            notif_title: '通知',
            notif_kicker: '校园图书馆 · 站内通知',
            notif_lead: '逾期提醒、预约可取与活动报名确认都会出现在这里。',
            notif_empty: '暂无未读通知',
            notif_recent_empty: '暂无通知',
            notif_unread_title: '未读通知',
            notif_recent_title: '最近通知',
            notif_mark_read: '标记已读',
            notif_mark_all: '全部标为已读',
            notif_overdue: '逾期提醒',
            notif_hold_ready: '预约可取',
            notif_rsvp: '报名确认',
            notif_system: '系统通知',
            notif_ok_read: '已标记为已读',
            notif_ok_read_all: '全部通知已标为已读',
            notif_err_csrf: '请求已失效，请重试',
            notif_err_db: '服务暂时不可用，请稍后再试',
            notif_err_invalid: '无效的请求',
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
            msg_reset_ok: '密码已重置，请使用新密码登录',
            /* ===== staff console + audit (roadmap item 12) ===== */
            nav_staff_console: '管理控制台',
            admin_title: '管理控制台 · 校园图书馆',
            admin_kicker: '校园图书馆 · 馆员工作台',
            admin_lead: '馆藏、活动、还书与操作审计。',
            admin_nav_books: '馆藏管理',
            admin_nav_events: '活动管理',
            admin_nav_loans: '还书处理',
            admin_nav_audit: '操作审计',
            admin_books_title: '馆藏管理',
            admin_events_title: '活动管理',
            admin_loans_title: '还书处理',
            admin_audit_title: '操作审计',
            admin_catalogue_title: '馆藏目录',
            admin_catalogue_desc: '最近 50 条馆藏记录。',
            admin_books_empty: '暂无馆藏记录',
            admin_add_book: '新增图书',
            admin_book_title: '书名',
            admin_book_author: '著者',
            admin_book_isbn: 'ISBN',
            admin_book_call_number: '索书号',
            admin_book_subject: '主题',
            admin_book_edition: '版本',
            admin_book_total: '馆藏册数',
            admin_add_book_btn: '保存图书',
            admin_events_list_title: '近期活动',
            admin_events_empty: '暂无活动',
            admin_create_event: '新建活动',
            admin_event_title: '活动标题',
            admin_event_body: '活动说明',
            admin_event_starts: '开始时间',
            admin_event_capacity: '容量（0 为不限）',
            admin_create_event_btn: '保存活动',
            admin_active_loans: '在借记录',
            admin_loans_empty: '暂无在借记录',
            admin_overdue: '已逾期',
            admin_return_title: '处理还书',
            admin_return_desc: '输入借阅编号（# 后的数字）完成还书。',
            admin_loan_id: '借阅编号',
            admin_return_btn: '确认还书',
            admin_audit_desc: '最近 50 条馆员操作记录。',
            admin_audit_empty: '暂无审计记录',
            admin_ok_book: '图书已保存',
            admin_ok_event: '活动已创建',
            admin_ok_returned: '还书已完成',
            admin_err_csrf: '请求已失效，请重试',
            admin_err_title: '标题不能为空且不超过 255 个字符',
            admin_err_author: '著者不能为空且不超过 128 个字符',
            admin_err_isbn: 'ISBN 不能超过 32 个字符',
            admin_err_call_number: '索书号不能超过 64 个字符',
            admin_err_subject: '主题不能超过 128 个字符',
            admin_err_edition: '版本不能超过 64 个字符',
            admin_err_count: '馆藏册数必须是非负整数',
            admin_err_body: '活动说明不能超过 2000 个字符',
            admin_err_starts: '请选择有效的开始时间',
            admin_err_capacity: '容量必须是非负整数',
            admin_err_dup: '该 ISBN 已存在',
            admin_err_not_on_loan: '该借阅编号不存在或已归还',
            admin_err_invalid: '无效的请求',
            admin_err_db: '服务暂时不可用，请稍后再试',
            admin_totp_link: '两步验证',
            /* ===== TOTP two-factor (roadmap item 17) ===== */
            totp_title: '两步验证 · 校园图书馆',
            totp_kicker: '校园图书馆 · 馆员安全',
            totp_hero_title: '输入验证码',
            totp_hero_lead: '请输入验证器应用中的 6 位验证码以完成登录。',
            totp_code_label: '验证码',
            totp_verify_btn: '验证并登录',
            totp_cancel_btn: '取消',
            totp_err_code: '验证码不正确',
            totp_err_replay: '该验证码已被使用，请等待下一个',
            totp_err_csrf: '请求已失效，请重试',
            totp_err_db: '服务暂时不可用，请稍后再试',
            totp_err_expired: '验证已超时，请重新登录',
            totp_err_invalid: '无效的请求',
            totp_enroll_title: '启用两步验证',
            totp_enroll_kicker: '校园图书馆 · 馆员安全',
            totp_enroll_lead: '用验证器应用扫描或手动输入以下密钥，然后输入应用生成的 6 位验证码确认。',
            totp_uri_label: '配置链接',
            totp_secret_label: '密钥',
            totp_secret_warning: '此密钥仅在启用前显示，请勿截图或分享。启用后页面不再显示它。',
            totp_confirm_label: '验证码',
            totp_confirm_btn: '确认并启用',
            totp_enabled_note: '两步验证已启用。',
            totp_ok_enabled: '两步验证已启用'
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
            msg_auth_expired: 'Your session has expired. Please sign in again.',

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

            /* reading history (roadmap item 18) */
            history_title: 'Reading history · Campus Library',
            history_kicker: 'Campus Library · Reading History',
            history_heading: 'Returned loans',
            history_lead: 'Every loan you have returned, most recently returned first.',
            history_empty: 'No reading history yet',
            history_borrowed: 'Borrowed',
            history_returned: 'Returned',
            history_returned_badge: 'Returned',
            /* profile (roadmap item 19) */
            profile_title: 'Profile · Campus Library',
            profile_kicker: 'Campus Library · Profile',
            profile_lead: 'Manage your display name and contact email. The display name is used in the home-page greeting.',
            profile_card_kicker: 'Account settings',
            profile_save_title: 'Update profile',
            profile_display_name: 'Display name',
            profile_display_name_placeholder: 'Up to 128 characters',
            profile_email: 'Email',
            profile_email_placeholder: 'reader@example.com',
            profile_save: 'Save',
            profile_ok: 'Profile saved',
            profile_err_name: 'Display name cannot exceed 128 characters',
            profile_err_email: 'That email address is invalid or exceeds 255 characters',
            profile_err_csrf: 'This request has expired. Please try again.',
            profile_err_db: 'Service temporarily unavailable. Please try again later.',
            profile_summary_title: 'Account information',
            profile_username: 'Username',
            profile_role: 'Role',
            profile_created: 'Registered',
            profile_last_login: 'Last sign-in',
            profile_privacy: 'Your profile is visible only to you; the reader id always comes from the signed-in session.',
            /* notifications (roadmap item 11) */
            nav_profile: 'Profile',
            nav_history: 'Reading history',
            nav_notifications: 'Notifications',
            notif_badge_aria: 'Notifications (unread count)',
            notif_title: 'Notifications',
            notif_kicker: 'Campus Library · Notifications',
            notif_lead: 'Overdue reminders, hold-ready notices and event RSVP confirmations appear here.',
            notif_empty: 'No unread notifications',
            notif_recent_empty: 'No notifications yet',
            notif_unread_title: 'Unread',
            notif_recent_title: 'Recent',
            notif_mark_read: 'Mark read',
            notif_mark_all: 'Mark all read',
            notif_overdue: 'Overdue',
            notif_hold_ready: 'Hold ready',
            notif_rsvp: 'RSVP confirmed',
            notif_system: 'System',
            notif_ok_read: 'Marked as read',
            notif_ok_read_all: 'All notifications marked as read',
            notif_err_csrf: 'This request has expired. Please try again.',
            notif_err_db: 'Service temporarily unavailable. Please try again later.',
            notif_err_invalid: 'Invalid request',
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
            msg_reset_ok: 'Password reset. Please sign in with your new password',
            /* ===== staff console + audit (roadmap item 12) ===== */
            nav_staff_console: 'Staff console',
            admin_title: 'Staff console · Campus Library',
            admin_kicker: 'Campus Library · Staff workspace',
            admin_lead: 'Catalogue, events, returns and the audit trail.',
            admin_nav_books: 'Catalogue',
            admin_nav_events: 'Events',
            admin_nav_loans: 'Returns',
            admin_nav_audit: 'Audit log',
            admin_books_title: 'Catalogue management',
            admin_events_title: 'Event management',
            admin_loans_title: 'Return processing',
            admin_audit_title: 'Audit log',
            admin_catalogue_title: 'Catalogue',
            admin_catalogue_desc: 'The 50 most recent catalogue records.',
            admin_books_empty: 'No catalogue records yet',
            admin_add_book: 'Add a book',
            admin_book_title: 'Title',
            admin_book_author: 'Author',
            admin_book_isbn: 'ISBN',
            admin_book_call_number: 'Call number',
            admin_book_subject: 'Subject',
            admin_book_edition: 'Edition',
            admin_book_total: 'Copies',
            admin_add_book_btn: 'Save book',
            admin_events_list_title: 'Upcoming events',
            admin_events_empty: 'No events yet',
            admin_create_event: 'Create an event',
            admin_event_title: 'Event title',
            admin_event_body: 'Description',
            admin_event_starts: 'Starts at',
            admin_event_capacity: 'Capacity (0 = unlimited)',
            admin_create_event_btn: 'Save event',
            admin_active_loans: 'Active loans',
            admin_loans_empty: 'No active loans',
            admin_overdue: 'Overdue',
            admin_return_title: 'Process a return',
            admin_return_desc: 'Enter the loan id (the number after #) to return it.',
            admin_loan_id: 'Loan id',
            admin_return_btn: 'Confirm return',
            admin_audit_desc: 'The 50 most recent staff actions.',
            admin_audit_empty: 'No audit entries yet',
            admin_ok_book: 'Book saved',
            admin_ok_event: 'Event created',
            admin_ok_returned: 'Return completed',
            admin_err_csrf: 'This request has expired. Please try again.',
            admin_err_title: 'Title is required and must be at most 255 characters',
            admin_err_author: 'Author is required and must be at most 128 characters',
            admin_err_isbn: 'ISBN must be at most 32 characters',
            admin_err_call_number: 'Call number must be at most 64 characters',
            admin_err_subject: 'Subject must be at most 128 characters',
            admin_err_edition: 'Edition must be at most 64 characters',
            admin_err_count: 'Copies must be a non-negative integer',
            admin_err_body: 'Description must be at most 2000 characters',
            admin_err_starts: 'Please choose a valid start time',
            admin_err_capacity: 'Capacity must be a non-negative integer',
            admin_err_dup: 'That ISBN already exists',
            admin_err_not_on_loan: 'That loan id does not exist or is already returned',
            admin_err_invalid: 'Invalid request',
            admin_err_db: 'Service temporarily unavailable. Please try again later.',
            admin_totp_link: 'Two-factor auth',
            /* ===== TOTP two-factor (roadmap item 17) ===== */
            totp_title: 'Two-factor verification · Campus Library',
            totp_kicker: 'Campus Library · Staff security',
            totp_hero_title: 'Enter your code',
            totp_hero_lead: 'Enter the 6-digit code from your authenticator app to finish signing in.',
            totp_code_label: 'Code',
            totp_verify_btn: 'Verify and sign in',
            totp_cancel_btn: 'Cancel',
            totp_err_code: 'That code is not correct',
            totp_err_replay: 'That code was already used; wait for the next one',
            totp_err_csrf: 'This request has expired. Please try again.',
            totp_err_db: 'Service temporarily unavailable. Please try again later.',
            totp_err_expired: 'Verification timed out; please sign in again',
            totp_err_invalid: 'Invalid request',
            totp_enroll_title: 'Enable two-factor authentication',
            totp_enroll_kicker: 'Campus Library · Staff security',
            totp_enroll_lead: 'Add the key below to your authenticator app, then confirm with the 6-digit code it shows.',
            totp_uri_label: 'Provisioning URI',
            totp_secret_label: 'Secret',
            totp_secret_warning: 'This secret is shown only before enrollment. Do not screenshot or share it; it is never shown again.',
            totp_confirm_label: 'Code',
            totp_confirm_btn: 'Confirm and enable',
            totp_enabled_note: 'Two-factor authentication is enabled.',
            totp_ok_enabled: 'Two-factor authentication enabled'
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
