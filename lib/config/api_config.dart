/// API 服务器配置。
///
/// 生产地址不写入源码，构建时通过 --dart-define=API_BASE_URL=... 注入。
/// 未注入时 baseUrl 为空字符串，网络请求会抛出明确的配置异常，
/// 但不影响本地记账、发票、PDF 等离线功能。
class ApiConfig {
  ApiConfig._();

  static const String baseUrl = String.fromEnvironment('API_BASE_URL');

  static bool get isConfigured => baseUrl.isNotEmpty;
}
