import 'package:flutter/material.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:intl/intl.dart';

import '../models/models.dart';
import '../theme.dart';

final _moneyFmt = NumberFormat('#,##0.00');
final _dateFmt = DateFormat('yyyy年M月d日');
final _shortDateFmt = DateFormat('M月d日');

String fmtMoney(double v) => _moneyFmt.format(v);

String fmtDate(DateTime d) => _dateFmt.format(d);

String fmtShortDate(DateTime d) => _shortDateFmt.format(d);

String fmtDateRange(DateTime start, DateTime? end) {
  if (end == null || start.year == end.year && start.month == end.month && start.day == end.day) {
    return fmtDate(start);
  }
  return '${fmtDate(start)} - ${fmtDate(end)}';
}

/// 显示不遮挡页面底部固定按钮（如保存/合并导出）的 SnackBar：
/// 通过 margin 上移到底部按钮上方，默认时长 2 秒。
void showToastAboveBottomBar(
  BuildContext context,
  String message, {
  Duration duration = const Duration(seconds: 2),
  SnackBarAction? action,
}) {
  ScaffoldMessenger.of(context).showSnackBar(
    SnackBar(
      content: Text(message),
      duration: duration,
      behavior: SnackBarBehavior.floating,
      margin: const EdgeInsets.fromLTRB(16, 0, 16, 84),
      action: action,
    ),
  );
}

/// 项目已报销切换按钮（图标按钮）：
/// - 未报销：勾选图标，点击弹出二次确认，确认后回调 [onToggle](true)
/// - 已报销：绿色实心勾选，点击直接回调 [onToggle](false)（动作安全可逆，无需确认）
class ReimbursedButton extends StatelessWidget {
  const ReimbursedButton({
    super.key,
    required this.reimbursed,
    required this.onToggle,
  });

  final bool reimbursed;
  final ValueChanged<bool> onToggle;

  Future<void> _handleTap(BuildContext context) async {
    if (reimbursed) {
      onToggle(false);
      return;
    }
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('标记为已报销'),
        content: const Text('该项目将不再计入年度未报销总额，确定标记为已报销吗？'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('确认')),
        ],
      ),
    );
    if (ok == true) onToggle(true);
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    if (reimbursed) {
      return IconButton(
        onPressed: () => _handleTap(context),
        tooltip: '取消已报销',
        visualDensity: VisualDensity.compact,
        icon: const Icon(Icons.check_circle, size: 22, color: Color(0xFF2B8A3E)),
      );
    }
    return IconButton(
      onPressed: () => _handleTap(context),
      tooltip: '标记为已报销',
      visualDensity: VisualDensity.compact,
      icon: Icon(Icons.check_circle_outline, size: 22, color: scheme.onSurfaceVariant),
    );
  }
}

/// 金额文本：¥ 小号、数字大号等宽
class MoneyText extends StatelessWidget {
  const MoneyText(
    this.amount, {
    super.key,
    this.size = 20,
    this.color,
    this.weight = FontWeight.w700,
    this.showSymbol = true,
    this.symbolSize,
  });

  final double amount;
  final double size;
  final Color? color;
  final FontWeight weight;
  final bool showSymbol;
  final double? symbolSize;

  @override
  Widget build(BuildContext context) {
    final c = color ?? Theme.of(context).colorScheme.onSurface;
    return Text.rich(
      TextSpan(
        style: TextStyle(color: c, fontSize: size, fontWeight: weight, fontFeatures: tabularFigures),
        children: [
          if (showSymbol)
            TextSpan(text: '¥ ', style: TextStyle(fontSize: symbolSize ?? size * 0.7, fontWeight: FontWeight.w600)),
          TextSpan(text: _moneyFmt.format(amount)),
        ],
      ),
    );
  }
}

/// 类别圆标
class CategoryAvatar extends StatelessWidget {
  const CategoryAvatar(this.category, {super.key, this.size = 40});

  final ExpenseCategory category;
  final double size;

  @override
  Widget build(BuildContext context) {
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        color: category.color.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(size * 0.32),
      ),
      child: Icon(category.icon, color: category.color, size: size * 0.52),
    );
  }
}

/// 空状态
class EmptyState extends StatelessWidget {
  const EmptyState({super.key, required this.icon, required this.title, this.subtitle, this.action});

  final IconData icon;
  final String title;
  final String? subtitle;

  /// 可选 CTA 按钮
  final Widget? action;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Container(
            width: 96,
            height: 96,
            decoration: BoxDecoration(
              color: scheme.primary.withValues(alpha: 0.08),
              shape: BoxShape.circle,
            ),
            child: Icon(icon, size: 44, color: scheme.primary.withValues(alpha: 0.6)),
          ),
          const SizedBox(height: 20),
          Text(title, style: Theme.of(context).textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w600)),
          if (subtitle != null) ...[
            const SizedBox(height: 8),
            Text(
              subtitle!,
              textAlign: TextAlign.center,
              style: Theme.of(context).textTheme.bodyMedium?.copyWith(color: scheme.onSurfaceVariant),
            ),
          ],
          if (action != null) ...[
            const SizedBox(height: 20),
            action!,
          ],
        ],
      ),
    );
  }
}

/// 日期选择块（表单中展示日期并点击选择）
class DateTile extends StatelessWidget {
  const DateTile({super.key, required this.label, required this.date, required this.onTap});

  final String label;
  final DateTime? date;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(14),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
        decoration: BoxDecoration(
          color: scheme.surfaceContainerLow,
          borderRadius: BorderRadius.circular(14),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(label, style: Theme.of(context).textTheme.bodySmall?.copyWith(color: scheme.onSurfaceVariant)),
            const SizedBox(height: 4),
            Text(
              date == null ? '未设置' : fmtDate(date!),
              style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                    fontWeight: FontWeight.w600,
                    color: date == null ? scheme.onSurfaceVariant : scheme.onSurface,
                  ),
            ),
          ],
        ),
      ),
    );
  }
}

/// 小标签胶囊
class PillTag extends StatelessWidget {
  const PillTag(this.text, {super.key, required this.color});

  final String text;
  final Color color;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(6),
      ),
      child: Text(
        text,
        style: TextStyle(fontSize: 11, color: color),
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
      ),
    );
  }
}

/// 渐变汇总头部卡片（首页年度汇总 / 项目详情合计共用）
class SummaryHeaderCard extends StatelessWidget {
  const SummaryHeaderCard({
    super.key,
    required this.header,
    this.headerIcon,
    this.leadingHero,
    this.subHeader,
    required this.amount,
    this.footer,
  });

  final String header;

  /// 头部小图标（与 [leadingHero] 二选一）
  final IconData? headerIcon;

  /// Hero 共享元素（列表页 → 详情页过渡）
  final Widget? leadingHero;

  final String? subHeader;
  final double amount;
  final String? footer;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final onPrimary = scheme.onPrimary;
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 28),
      decoration: BoxDecoration(
        gradient: const LinearGradient(
          begin: Alignment.bottomCenter,
          end: Alignment.topCenter,
          colors: [
            Color(0xFF083344),
            Color(0xFF0E7490),
            Color(0xFF22B8CF),
            Color(0xFF67E8F9),
          ],
        ),
        borderRadius: BorderRadius.circular(24),
        boxShadow: [
          BoxShadow(
            color: const Color(0xFF0E7490).withValues(alpha: 0.3),
            blurRadius: 20,
            offset: const Offset(0, 8),
          ),
        ],
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              if (leadingHero != null) ...[
                leadingHero!,
                const SizedBox(width: 12),
              ] else if (headerIcon != null) ...[
                Icon(headerIcon, size: 16, color: onPrimary.withValues(alpha: 0.85)),
                const SizedBox(width: 6),
              ],
              Text(header, style: TextStyle(fontSize: 14, color: onPrimary.withValues(alpha: 0.85))),
            ],
          ),
          if (subHeader != null) ...[
            const SizedBox(height: 6),
            Text(subHeader!, style: TextStyle(fontSize: 13, color: onPrimary.withValues(alpha: 0.85))),
          ],
          const SizedBox(height: 14),
          TweenAnimationBuilder<double>(
            tween: Tween(begin: 0, end: amount),
            duration: 500.ms,
            curve: Curves.easeOutCubic,
            builder: (context, value, _) => Text.rich(
              TextSpan(
                style: TextStyle(color: onPrimary, fontSize: 36, fontWeight: FontWeight.w800, fontFeatures: tabularFigures),
                children: [
                  TextSpan(text: '¥ ', style: TextStyle(fontSize: 22, fontWeight: FontWeight.w700)),
                  TextSpan(text: fmtMoney(value)),
                ],
              ),
            ),
          ),
          if (footer != null) ...[
            const SizedBox(height: 14),
            Text(footer!, style: TextStyle(fontSize: 13, color: onPrimary.withValues(alpha: 0.85))),
          ],
        ],
      ),
    );
  }
}

/// 骨架屏：加载态占位块（微光扫过）
class SkeletonBox extends StatelessWidget {
  const SkeletonBox({super.key, this.width, this.height = 16, this.radius = 8});

  final double? width;
  final double height;
  final double radius;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
      width: width,
      height: height,
      decoration: BoxDecoration(
        color: scheme.surfaceContainerHighest.withValues(alpha: 0.6),
        borderRadius: BorderRadius.circular(radius),
      ),
    ).animate(onPlay: (c) => c.repeat()).shimmer(duration: 1500.ms, color: scheme.surface);
  }
}

/// 骨架屏：卡片列表占位
class SkeletonList extends StatelessWidget {
  const SkeletonList({super.key, this.itemCount = 3, this.headerHeight = 120});

  final int itemCount;
  final double headerHeight;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 4, 16, 24),
      children: [
        SkeletonBox(height: headerHeight, radius: 24),
        const SizedBox(height: 20),
        for (var i = 0; i < itemCount; i++)
          Padding(
            padding: const EdgeInsets.only(bottom: 12),
            child: Container(
              padding: const EdgeInsets.all(18),
              decoration: BoxDecoration(
                color: scheme.surfaceContainerLow,
                borderRadius: BorderRadius.circular(24),
              ),
              child: Row(
                children: [
                  const SkeletonBox(width: 48, height: 48, radius: 16),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: const [
                        SkeletonBox(width: 140),
                        SizedBox(height: 8),
                        SkeletonBox(width: 200, height: 12),
                      ],
                    ),
                  ),
                  const SizedBox(width: 8),
                  const SkeletonBox(width: 64, height: 18),
                ],
              ),
            ),
          ),
      ],
    );
  }
}
