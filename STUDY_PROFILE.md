# 画像服务

仅在完成隐私告知并取得向对应供应商提供脱敏评价的授权后启用。正则脱敏不能保证去除所有个人信息。变更供应商需重新核对授权范围。

使用 sudoedit 在服务器权限 0600 的 /etc/campusflow/backend.env 中配置 CF_STUDY_PROFILE_API_KEY，禁止用命令行参数、聊天或 Git 传递密钥。名单为逗号分隔的授权用户数字 ID，空名单不调用。

    CF_STUDY_PROFILE_ENABLED=false
    CF_STUDY_PROFILE_ALLOWED_USERS=
    CF_STUDY_PROFILE_ENDPOINT=https://api.deepseek.com/chat/completions
    CF_STUDY_PROFILE_MODEL=deepseek-flash
    CF_STUDY_PROFILE_INTERVAL=PT15M
    CF_STUDY_PROFILE_TIMEOUT=PT15S
    CF_STUDY_PROFILE_DAILY_LIMIT=50

百炼北京使用 https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions 和 qwen-plus，配套更换密钥。核对地址和名单后才将开关改为 true，执行 systemctl restart campusflow。撤回同意需移除 ID 并重启，已存画像按留存要求处理。

每轮至多 12 人串行处理，失败延后 30 分钟。最近 30 条未撤回评价按正文和评分去重，单条最多 200 字符。额度按单进程 UTC 日累计，重启清零，请另设供应商预算限制。通过 generated_at、revision 和本人登录后的 GET /api/user/recommendation-profile 核验，勿输出正文或密钥。关闭并重启后接口返回空偏好。
