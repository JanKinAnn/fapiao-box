import 'package:flutter/material.dart';

import '../models/models.dart';
import '../widgets/widgets.dart';

/// 新建项目（全屏对话框，避免底部弹层+键盘导致的卡顿）
class NewProjectPage extends StatefulWidget {
  const NewProjectPage({super.key});

  @override
  State<NewProjectPage> createState() => _NewProjectPageState();
}

class _NewProjectPageState extends State<NewProjectPage> {
  final _titleCtrl = TextEditingController();
  final _purposeCtrl = TextEditingController();
  DateTime _start = DateTime.now();
  DateTime? _end;
  ProjectType _type = ProjectType.business;
  final _formKey = GlobalKey<FormState>();

  @override
  void dispose() {
    _titleCtrl.dispose();
    _purposeCtrl.dispose();
    super.dispose();
  }

  Future<void> _pickStart() async {
    final d = await showDatePicker(
      context: context,
      initialDate: _start,
      firstDate: DateTime(2020),
      lastDate: DateTime(2100),
    );
    if (d != null) {
      setState(() {
        _start = d;
        if (_end != null && _end!.isBefore(d)) _end = d;
      });
    }
  }

  Future<void> _pickEnd() async {
    final d = await showDatePicker(
      context: context,
      initialDate: _end ?? _start,
      firstDate: _start,
      lastDate: DateTime(2100),
    );
    if (d != null) setState(() => _end = d);
  }

  void _save() {
    if (!_formKey.currentState!.validate()) return;
    Navigator.pop(
      context,
      Project(
        title: _titleCtrl.text.trim(),
        purpose: _purposeCtrl.text.trim().isEmpty ? null : _purposeCtrl.text.trim(),
        startDate: _start,
        endDate: _end,
        type: _type,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('新建项目'),
        leading: IconButton(
          icon: const Icon(Icons.close),
          onPressed: () => Navigator.pop(context),
        ),
      ),
      body: SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(20, 12, 20, 24),
        child: Form(
          key: _formKey,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              SegmentedButton<ProjectType>(
                segments: const [
                  ButtonSegment(value: ProjectType.business, label: Text('出差')),
                  ButtonSegment(value: ProjectType.daily, label: Text('日常')),
                ],
                selected: {_type},
                onSelectionChanged: (s) => setState(() => _type = s.first),
              ),
              const SizedBox(height: 14),
              TextFormField(
                controller: _titleCtrl,
                autofocus: true,
                decoration: InputDecoration(
                  labelText: '项目标题',
                  hintText: _type == ProjectType.business ? '如：齐齐哈尔试验' : '如：顺丰邮寄费',
                ),
                validator: (v) => v == null || v.trim().isEmpty ? '请输入标题' : null,
              ),
              const SizedBox(height: 14),
              TextFormField(
                controller: _purposeCtrl,
                decoration: const InputDecoration(labelText: '事由（可选）'),
              ),
              const SizedBox(height: 14),
              Row(
                children: [
                  Expanded(
                    child: DateTile(label: '起始时间', date: _start, onTap: _pickStart),
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: DateTile(label: '结束时间', date: _end, onTap: _pickEnd),
                  ),
                ],
              ),
              const SizedBox(height: 24),
              FilledButton(onPressed: _save, child: const Text('创建')),
            ],
          ),
        ),
      ),
    );
  }
}
