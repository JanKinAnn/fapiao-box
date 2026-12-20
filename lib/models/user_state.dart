/// 账号状态模型：与后端 /auth/*、/me 返回的 user JSON 对应。
///
/// 注意：这些数据只存本机 secure storage，不进 SQLite，也不上传业务数据。
class Entitlements {
  const Entitlements({
    required this.customPrefix,
    required this.customMailboxConfig,
  });

  final bool customPrefix;
  final bool customMailboxConfig;

  factory Entitlements.fromJson(Map<String, dynamic> json) => Entitlements(
    customPrefix: json['customPrefix'] == true,
    customMailboxConfig: json['customMailboxConfig'] == true,
  );

  Map<String, dynamic> toJson() => {
    'customPrefix': customPrefix,
    'customMailboxConfig': customMailboxConfig,
  };
}

/// 服务端下发的收件邮箱连接信息（IMAP 凭据由服务端统一分配，App 只读使用）
class MailboxConfig {
  const MailboxConfig({
    required this.status,
    this.address,
    this.username,
    this.password,
    this.imapHost,
    this.imapPort,
    this.imapSsl = true,
  });

  /// pending / active / error / deleted
  final String status;
  final String? address;
  final String? username;
  final String? password;
  final String? imapHost;
  final int? imapPort;
  final bool imapSsl;

  /// 凭据齐全且服务端确认已开通
  bool get isReady =>
      status == 'active' &&
      (username ?? '').isNotEmpty &&
      (password ?? '').isNotEmpty &&
      (imapHost ?? '').isNotEmpty;

  factory MailboxConfig.fromJson(Map<String, dynamic> json) => MailboxConfig(
    status: json['status'] as String? ?? 'pending',
    address: json['address'] as String?,
    username: json['username'] as String?,
    password: json['password'] as String?,
    imapHost: json['imapHost'] as String?,
    imapPort: (json['imapPort'] as num?)?.toInt(),
    imapSsl: json['imapSsl'] != false,
  );

  Map<String, dynamic> toJson() => {
    'status': status,
    'address': address,
    'username': username,
    'password': password,
    'imapHost': imapHost,
    'imapPort': imapPort,
    'imapSsl': imapSsl,
  };
}

/// 自定义前缀修改额度（每个自然月最多 3 次，由服务端统计）
class PrefixChangeQuota {
  const PrefixChangeQuota({
    this.limit = 3,
    this.used = 0,
    this.remaining = 3,
    this.resetsAt,
    this.resetDate,
  });

  final int limit;
  final int used;
  final int remaining;

  /// 额度重置时间（ISO8601）
  final String? resetsAt;

  /// 额度重置日期（yyyy-MM-dd，北京时间下月 1 日）
  final String? resetDate;

  bool get isExhausted => remaining <= 0;

  factory PrefixChangeQuota.fromJson(Map<String, dynamic> json) {
    final limit = (json['limit'] as num?)?.toInt() ?? 3;
    final used = (json['used'] as num?)?.toInt() ?? 0;
    final remainingRaw = (json['remaining'] as num?)?.toInt();
    return PrefixChangeQuota(
      limit: limit,
      used: used,
      remaining: remainingRaw ?? (limit > used ? limit - used : 0),
      resetsAt: json['resetsAt'] as String?,
      resetDate: json['resetDate'] as String?,
    );
  }

  Map<String, dynamic> toJson() => {
    'limit': limit,
    'used': used,
    'remaining': remaining,
    'resetsAt': resetsAt,
    'resetDate': resetDate,
  };
}

class MailAccount {
  const MailAccount({
    required this.assignedAddress,
    this.originalAddress,
    required this.prefixLocked,
    this.customPrefix,
    this.adminPrefix,
    this.domain,
    this.prefixChange,
    this.mailbox,
  });

  /// 当前生效收件地址（自定义/管理员设置后即为新地址，如 ab12@example.com）
  final String? assignedAddress;

  /// 原地址：系统分配的 8 位地址，设置自定义前缀后仍作为账号主地址保持有效
  final String? originalAddress;
  final bool prefixLocked;

  /// 付费用户自定义的 4 位前缀
  final String? customPrefix;

  /// 管理员后台设置的前缀（优先级最高）
  final String? adminPrefix;
  final String? domain;

  /// 服务端返回的邮箱域名；为空时从当前收件地址中提取；仍为空则返回空字符串。
  String get effectiveMailDomain {
    final d = domain?.trim() ?? '';
    if (d.isNotEmpty) return d;
    final addr = (assignedAddress ?? originalAddress ?? '').trim();
    final at = addr.indexOf('@');
    if (at >= 0 && at + 1 < addr.length) return addr.substring(at + 1);
    return '';
  }

  /// 当月自定义前缀修改额度（旧缓存可能没有该字段）
  final PrefixChangeQuota? prefixChange;

  /// 服务端邮箱账号状态与连接信息（旧版本缓存可能没有该字段）
  final MailboxConfig? mailbox;

  /// 是否由管理员设置了前缀
  bool get hasAdminPrefix => (adminPrefix ?? '').isNotEmpty;

  /// 是否正在使用付费自定义前缀
  bool get hasCustomPrefix => (customPrefix ?? '').isNotEmpty;

  /// 是否使用了非原地址的前缀（可切回原地址）
  bool get canResetPrefix => hasAdminPrefix || hasCustomPrefix;

  /// 原地址是否与当前地址不同（需要单独展示原地址仍可收信）
  bool get hasDifferentOriginal =>
      (originalAddress ?? '').isNotEmpty && originalAddress != assignedAddress;

  /// 当月修改额度（缺省按每月 3 次、已用 0 次处理）
  PrefixChangeQuota get changeQuota =>
      prefixChange ?? const PrefixChangeQuota();

  factory MailAccount.fromJson(Map<String, dynamic> json) {
    final mb = json['mailbox'];
    final pc = json['prefixChange'];
    final original = (json['originalAddress'] as String?)?.trim();
    final legacyDefault = (json['defaultAddress'] as String?)?.trim();
    return MailAccount(
      assignedAddress: json['assignedAddress'] as String?,
      originalAddress: (original != null && original.isNotEmpty)
          ? original
          : (legacyDefault != null && legacyDefault.isNotEmpty
                ? legacyDefault
                : null),
      prefixLocked: json['prefixLocked'] == true,
      customPrefix: json['customPrefix'] as String?,
      adminPrefix: json['adminPrefix'] as String?,
      domain: json['domain'] as String?,
      prefixChange: pc is Map
          ? PrefixChangeQuota.fromJson(Map<String, dynamic>.from(pc))
          : null,
      mailbox: mb is Map
          ? MailboxConfig.fromJson(Map<String, dynamic>.from(mb))
          : null,
    );
  }

  Map<String, dynamic> toJson() => {
    'assignedAddress': assignedAddress,
    'originalAddress': originalAddress,
    // 兼容旧字段名（与 originalAddress 相同）
    'defaultAddress': originalAddress,
    'prefixLocked': prefixLocked,
    'customPrefix': customPrefix,
    'adminPrefix': adminPrefix,
    'domain': domain,
    'prefixChange': prefixChange?.toJson(),
    'mailbox': mailbox?.toJson(),
  };
}

class Purchase {
  const Purchase({this.purchasedAt, this.expiresAt, this.duration});

  final String? purchasedAt;

  /// 到期时间（ISO8601）；null 表示永久/未购买
  final String? expiresAt;

  /// month / year / forever（仅当前付费生效时有值）
  final String? duration;

  factory Purchase.fromJson(Map<String, dynamic> json) => Purchase(
    purchasedAt: json['purchasedAt'] as String?,
    expiresAt: json['expiresAt'] as String?,
    duration: json['duration'] as String?,
  );

  Map<String, dynamic> toJson() => {
    'purchasedAt': purchasedAt,
    'expiresAt': expiresAt,
    'duration': duration,
  };
}

class UserState {
  const UserState({
    required this.id,
    required this.email,
    this.nickname,
    required this.mustChangePassword,
    required this.plan,
    this.planExpired = false,
    required this.entitlements,
    required this.mailAccount,
    required this.purchase,
  });

  final int id;
  final String email;
  final String? nickname;

  /// 管理员重置密码后为 true：登录后需强制改密（后端同时硬阻断业务端点）
  final bool mustChangePassword;

  /// 当前生效套餐：free / paid
  final String plan;

  /// 曾付费但已到期（到期后地址自动回退为默认前缀）
  final bool planExpired;
  final Entitlements entitlements;
  final MailAccount mailAccount;
  final Purchase purchase;

  bool get isPaid => plan == 'paid';

  /// 当前生效收件地址
  String? get mailAddress => mailAccount.assignedAddress;

  factory UserState.fromJson(Map<String, dynamic> json) => UserState(
    id: json['id'] as int,
    email: json['email'] as String,
    nickname: json['nickname'] as String?,
    mustChangePassword: json['mustChangePassword'] == true,
    plan: json['plan'] as String? ?? 'free',
    planExpired: json['planExpired'] == true,
    entitlements: Entitlements.fromJson(_map(json['entitlements'])),
    mailAccount: MailAccount.fromJson(_map(json['mailAccount'])),
    purchase: Purchase.fromJson(_map(json['purchase'])),
  );

  Map<String, dynamic> toJson() => {
    'id': id,
    'email': email,
    'nickname': nickname,
    'mustChangePassword': mustChangePassword,
    'plan': plan,
    'planExpired': planExpired,
    'entitlements': entitlements.toJson(),
    'mailAccount': mailAccount.toJson(),
    'purchase': purchase.toJson(),
  };
}

/// 宽容解析嵌套 map（兼容任何 Map 实现，缺失返回空 map）
Map<String, dynamic> _map(Object? value) {
  if (value is Map) return Map<String, dynamic>.from(value);
  return {};
}

/// 套餐有效期文案：month → 1 个月 / year → 1 年 / forever → 永久
String durationLabel(String? duration) {
  switch (duration) {
    case 'month':
      return '1 个月';
    case 'year':
      return '1 年';
    case 'forever':
      return '永久';
    default:
      return '';
  }
}

/// 把 ISO8601 到期时间格式化为 yyyy-MM-dd（本地时区）；无效返回 null
String? formatExpiryDate(String? iso) {
  if (iso == null || iso.isEmpty) return null;
  final dt = DateTime.tryParse(iso)?.toLocal();
  if (dt == null) return null;
  String two(int n) => n.toString().padLeft(2, '0');
  return '${dt.year}-${two(dt.month)}-${two(dt.day)}';
}
