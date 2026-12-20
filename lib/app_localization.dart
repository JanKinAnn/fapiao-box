import 'package:flutter/widgets.dart';
import 'package:flutter_localizations/flutter_localizations.dart';

/// 应用本地化配置（唯一来源）。
///
/// 界面文案全部为简体中文，Material 内置组件（日期选择器、时间选择器、
/// 文本选择菜单等）也需要跟随中文，否则 showDatePicker 会显示英文月份与
/// OK / CANCEL 按钮。测试里同样复用这里的配置，保证与线上一致。
const Locale appLocale = Locale('zh', 'CN');

const List<Locale> appSupportedLocales = <Locale>[appLocale];

const List<LocalizationsDelegate<dynamic>> appLocalizationsDelegates =
    <LocalizationsDelegate<dynamic>>[
      GlobalMaterialLocalizations.delegate,
      GlobalWidgetsLocalizations.delegate,
      GlobalCupertinoLocalizations.delegate,
    ];
