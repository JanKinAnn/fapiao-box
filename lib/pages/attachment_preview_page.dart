import 'dart:io';

import 'package:flutter/material.dart';
import 'package:pdfrx/pdfrx.dart';

import '../services/file_service.dart';
import '../services/pdf_font_fix.dart';
import '../services/share_intent_service.dart';
import '../widgets/widgets.dart';

/// 附件预览：PDF 用 pdfrx 预览（内置中文字体回退，修复未嵌入字体的票据缺字），
/// 图片全屏缩放查看。
///
/// 传入 [shareText] 时底部显示「分享」按钮，由用户主动点击后才弹出系统分享菜单。
class AttachmentPreviewPage extends StatefulWidget {
  const AttachmentPreviewPage({
    super.key,
    required this.path,
    this.title,
    this.subtitle,
    this.shareText,
  });

  final String path;

  /// 标题，默认取文件名
  final String? title;

  /// 分享条上的补充说明，如「共 8 个附件 · 合计 ¥1,234.00」
  final String? subtitle;

  /// 非空时启用分享按钮，内容作为分享附带的文字
  final String? shareText;

  /// 图片解码上限宽度（大图按此尺寸解码，避免整图解码卡顿）
  static const int imageDecodeMaxWidth = 1600;

  /// 构建图片解码 Provider：大图经 ResizeImage 限宽解码
  static ImageProvider buildImageProvider(String path) =>
      ResizeImage(FileImage(File(path)), width: imageDecodeMaxWidth);

  @override
  State<AttachmentPreviewPage> createState() => _AttachmentPreviewPageState();
}

class _AttachmentPreviewPageState extends State<AttachmentPreviewPage> {
  bool _sharing = false;

  Future<void> _share() async {
    final text = widget.shareText;
    if (text == null || _sharing) return;
    setState(() => _sharing = true);
    try {
      await ShareIntentService.shareFile(widget.path, text);
    } catch (e) {
      if (mounted) showToastAboveBottomBar(context, '分享失败：$e');
    } finally {
      if (mounted) setState(() => _sharing = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final isImage = FileService.isImagePath(widget.path);
    final name = widget.path.split('/').last;
    final canShare = widget.shareText != null;
    final subtitle = widget.subtitle;
    return Scaffold(
      appBar: AppBar(
        title: Text(
          widget.title ?? name,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
      ),
      body: isImage
          ? InteractiveViewer(
              minScale: 0.5,
              maxScale: 6,
              child: Center(
                child: Image(
                  image: AttachmentPreviewPage.buildImageProvider(widget.path),
                ),
              ),
            )
          : PdfViewer.file(widget.path, fontManager: PdfFontFix.fontManager),
      bottomNavigationBar: canShare
          ? SafeArea(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 8, 16, 16),
                child: Row(
                  mainAxisAlignment: MainAxisAlignment.end,
                  children: [
                    if (subtitle != null && subtitle.isNotEmpty)
                      Expanded(
                        child: Text(
                          subtitle,
                          style: Theme.of(context).textTheme.bodySmall
                              ?.copyWith(
                                color: Theme.of(context)
                                    .colorScheme
                                    .onSurfaceVariant,
                              ),
                        ),
                      ),
                    const SizedBox(width: 12),
                    FilledButton.icon(
                      onPressed: _sharing ? null : _share,
                      icon: _sharing
                          ? const SizedBox(
                              width: 18,
                              height: 18,
                              child: CircularProgressIndicator(
                                strokeWidth: 2.5,
                                color: Colors.white,
                              ),
                            )
                          : const Icon(Icons.ios_share),
                      label: Text(_sharing ? '正在分享…' : '分享'),
                    ),
                  ],
                ),
              ),
            )
          : null,
    );
  }
}
