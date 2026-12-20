import 'package:flutter/foundation.dart';
import 'package:path/path.dart' as p;
import 'package:sqflite/sqflite.dart';

import '../models/models.dart';

/// SQLite 数据访问层（单例）
class DbService {
  DbService._();
  static final DbService instance = DbService._();

  Future<Database>? _dbFuture;

  Future<Database> get db => _dbFuture ??= _open();

  Future<Database> _open() async {
    final dir = await getDatabasesPath();
    final database = await openDatabase(
      p.join(dir, 'trip_expense.db'),
      version: 11,
      onConfigure: (db) => db.execute('PRAGMA foreign_keys = ON'),
      onCreate: (db, version) async {
        await db.execute('''
CREATE TABLE projects (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  title TEXT NOT NULL,
  purpose TEXT,
  start_date TEXT NOT NULL,
  end_date TEXT,
  type TEXT NOT NULL DEFAULT 'business',
  reimbursed INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL
)''');
        await db.execute('''
CREATE TABLE expenses (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  project_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  category TEXT NOT NULL,
  title TEXT NOT NULL,
  amount REAL NOT NULL,
  date TEXT NOT NULL,
  vendor TEXT,
  type TEXT NOT NULL,
  file_paths TEXT NOT NULL DEFAULT '',
  payment_no TEXT,
  payment_nos TEXT NOT NULL DEFAULT '',
  payment_amounts TEXT NOT NULL DEFAULT '',
  source_file_paths TEXT NOT NULL DEFAULT '',
  date_from TEXT,
  date_to TEXT,
  from_station TEXT,
  to_station TEXT,
  notes TEXT
)''');
        await db.execute('''
CREATE TABLE mails (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  uid INTEGER NOT NULL,
  subject TEXT,
  sender TEXT,
  received_at TEXT,
  imported INTEGER NOT NULL DEFAULT 0,
  links TEXT,
  UNIQUE(uid)
)''');
        await db.execute('''
CREATE TABLE mail_attachments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  mail_id INTEGER NOT NULL REFERENCES mails(id) ON DELETE CASCADE,
  path TEXT NOT NULL,
  kind TEXT NOT NULL DEFAULT 'unknown'
)''');
        await db.execute('''
CREATE TABLE mail_deleted (
  uid INTEGER PRIMARY KEY
)''');
        await db.execute('''
CREATE TABLE mail_scanned (
  uid INTEGER PRIMARY KEY
)''');
      },
      onUpgrade: (db, oldVersion, newVersion) async {
        if (oldVersion < 2) {
          await db.execute('ALTER TABLE expenses ADD COLUMN payment_no TEXT');
          await db.execute('ALTER TABLE expenses ADD COLUMN check_in TEXT');
          await db.execute('ALTER TABLE expenses ADD COLUMN check_out TEXT');
          await db.execute('ALTER TABLE expenses ADD COLUMN from_station TEXT');
          await db.execute('ALTER TABLE expenses ADD COLUMN to_station TEXT');
        }
        if (oldVersion < 3) {
          final cols = await db.rawQuery('PRAGMA table_info(expenses)');
          final names = cols.map((c) => c['name'] as String).toSet();
          if (!names.contains('date_from')) {
            await db.execute('ALTER TABLE expenses ADD COLUMN date_from TEXT');
          }
          if (names.contains('check_in')) {
            await db.execute(
              'UPDATE expenses SET date_from = check_in WHERE date_from IS NULL',
            );
          }
          if (!names.contains('date_to')) {
            await db.execute('ALTER TABLE expenses ADD COLUMN date_to TEXT');
          }
          if (names.contains('check_out')) {
            await db.execute(
              'UPDATE expenses SET date_to = check_out WHERE date_to IS NULL',
            );
          }
          if (!names.contains('notes')) {
            await db.execute('ALTER TABLE expenses ADD COLUMN notes TEXT');
          }
          await db.execute('''
CREATE TABLE IF NOT EXISTS mails (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  uid INTEGER NOT NULL,
  subject TEXT,
  sender TEXT,
  received_at TEXT,
  imported INTEGER NOT NULL DEFAULT 0,
  UNIQUE(uid)
)''');
          await db.execute('''
CREATE TABLE IF NOT EXISTS mail_attachments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  mail_id INTEGER NOT NULL REFERENCES mails(id) ON DELETE CASCADE,
  path TEXT NOT NULL,
  kind TEXT NOT NULL DEFAULT 'unknown'
)''');
        }
        if (oldVersion < 4) {
          final cols = await db.rawQuery('PRAGMA table_info(expenses)');
          final names = cols.map((c) => c['name'] as String).toSet();
          if (!names.contains('payment_nos')) {
            await db.execute(
              "ALTER TABLE expenses ADD COLUMN payment_nos TEXT NOT NULL DEFAULT ''",
            );
            await db.execute(
              "UPDATE expenses SET payment_nos = payment_no WHERE payment_no IS NOT NULL AND payment_no != ''",
            );
          }
        }
        if (oldVersion < 5) {
          final cols = await db.rawQuery('PRAGMA table_info(mails)');
          final names = cols.map((c) => c['name'] as String).toSet();
          if (!names.contains('links')) {
            await db.execute('ALTER TABLE mails ADD COLUMN links TEXT');
          }
        }
        if (oldVersion < 6) {
          await db.execute('''
CREATE TABLE IF NOT EXISTS mail_deleted (
  uid INTEGER PRIMARY KEY
)''');
        }
        if (oldVersion < 7) {
          await db.execute('''
CREATE TABLE IF NOT EXISTS mail_scanned (
  uid INTEGER PRIMARY KEY
)''');
        }
        if (oldVersion < 8) {
          final cols = await db.rawQuery('PRAGMA table_info(trips)');
          final names = cols.map((c) => c['name'] as String).toSet();
          if (!names.contains('reimbursed')) {
            await db.execute(
              'ALTER TABLE trips ADD COLUMN reimbursed INTEGER NOT NULL DEFAULT 0',
            );
          }
        }
        if (oldVersion < 9) {
          await migrateV9(db, oldVersion, 9);
        }
        if (oldVersion < 10) {
          await db.execute(
            "ALTER TABLE expenses ADD COLUMN source_file_paths TEXT NOT NULL DEFAULT ''",
          );
        }
        if (oldVersion < 11) {
          await db.execute(
            "ALTER TABLE expenses ADD COLUMN payment_amounts TEXT NOT NULL DEFAULT ''",
          );
        }
      },
    );
    return database;
  }

  /// v8 → v9 迁移：表/列物理改名 + type 列 + kind 改名
  static Future<void> migrateV9(
    Database db,
    int oldVersion,
    int newVersion,
  ) async {
    if (oldVersion >= 9) return;
    final tables = await db.rawQuery(
      "SELECT name FROM sqlite_master WHERE type='table' AND name='trips'",
    );
    if (tables.isNotEmpty) {
      await db.execute('ALTER TABLE trips RENAME TO projects');
    }
    final expCols = await db.rawQuery('PRAGMA table_info(expenses)');
    if (expCols.any((c) => c['name'] == 'trip_id')) {
      await db.execute(
        'ALTER TABLE expenses RENAME COLUMN trip_id TO project_id',
      );
    }
    final projCols = await db.rawQuery('PRAGMA table_info(projects)');
    if (!projCols.any((c) => c['name'] == 'type')) {
      await db.execute(
        "ALTER TABLE projects ADD COLUMN type TEXT NOT NULL DEFAULT 'business'",
      );
    }
    await db.execute(
      "UPDATE mail_attachments SET kind='detail' WHERE kind='itinerary'",
    );
  }

  // ---------------- Project ----------------

  Future<int> insertProject(Project project) async =>
      (await db).insert('projects', project.toMap());
  Future<void> updateProject(Project project) async {
    await (await db).update(
      'projects',
      project.toMap(),
      where: 'id = ?',
      whereArgs: [project.id],
    );
  }

  Future<void> deleteProject(int id) async {
    await (await db).delete('projects', where: 'id = ?', whereArgs: [id]);
  }

  /// 带合计金额与发票数的项目列表
  Future<List<(Project, double, int)>> listProjects() async {
    final rows = await (await db).rawQuery('''
SELECT t.*, COALESCE(SUM(e.amount), 0) AS total, COUNT(e.id) AS cnt
FROM projects t LEFT JOIN expenses e ON e.project_id = t.id
GROUP BY t.id
ORDER BY t.start_date DESC, t.id DESC
''');
    return rows
        .map(
          (r) => (
            Project.fromMap(r),
            (r['total'] as num).toDouble(),
            r['cnt'] as int,
          ),
        )
        .toList();
  }

  Future<Project?> getProject(int id) async {
    final rows = await (await db).query(
      'projects',
      where: 'id = ?',
      whereArgs: [id],
    );
    return rows.isEmpty ? null : Project.fromMap(rows.first);
  }

  /// 切换项目的已报销状态
  Future<void> setProjectReimbursed(int id, bool reimbursed) async {
    await (await db).update(
      'projects',
      {'reimbursed': reimbursed ? 1 : 0},
      where: 'id = ?',
      whereArgs: [id],
    );
  }

  // ---------------- Expense ----------------

  Future<int> insertExpense(Expense expense) async =>
      (await db).insert('expenses', expense.toMap());

  Future<void> updateExpense(Expense expense) async {
    await (await db).update(
      'expenses',
      expense.toMap(),
      where: 'id = ?',
      whereArgs: [expense.id],
    );
  }

  Future<void> deleteExpense(int id) async {
    await (await db).delete('expenses', where: 'id = ?', whereArgs: [id]);
  }

  Future<List<Expense>> listExpenses(int projectId) async {
    final rows = await (await db).query(
      'expenses',
      where: 'project_id = ?',
      whereArgs: [projectId],
      orderBy: 'date ASC, id ASC',
    );
    return rows.map(Expense.fromMap).toList();
  }

  Future<Expense?> getExpense(int id) async {
    final rows = await (await db).query(
      'expenses',
      where: 'id = ?',
      whereArgs: [id],
    );
    return rows.isEmpty ? null : Expense.fromMap(rows.first);
  }

  /// 年度未报销合计（已报销项目的费用不计入）。
  /// 年度归属按项目起始日期而非费用日期：
  /// 今年创建的项目，其全部费用（含去年开票）计入当年总额。
  Future<double> yearTotal(int year) async {
    final rows = await (await db).rawQuery(
      '''
SELECT COALESCE(SUM(e.amount), 0) AS total
FROM expenses e
JOIN projects t ON t.id = e.project_id
WHERE t.start_date LIKE ? AND t.reimbursed = 0
''',
      ['$year%'],
    );
    return (rows.first['total'] as num).toDouble();
  }

  // ---------------- Mail ----------------

  /// 插入邮件，已存在（同 uid）返回 null
  Future<int?> insertMail({
    required int uid,
    required String subject,
    required String sender,
    required DateTime receivedAt,
    List<String>? links,
  }) async {
    final d = await db;
    final exists = await d.query(
      'mails',
      columns: ['id'],
      where: 'uid = ?',
      whereArgs: [uid],
    );
    if (exists.isNotEmpty) return null;
    return d.insert('mails', {
      'uid': uid,
      'subject': subject,
      'sender': sender,
      'received_at': receivedAt.toIso8601String(),
      if (links != null && links.isNotEmpty) 'links': links.join('\n'),
    });
  }

  Future<List<String>> mailLinks(int mailId) async {
    final rows = await (await db).query(
      'mails',
      columns: ['links'],
      where: 'id = ?',
      whereArgs: [mailId],
    );
    final raw = rows.isEmpty ? null : rows.first['links'] as String?;
    if (raw == null || raw.isEmpty) return const [];
    return raw.split('\n').where((s) => s.trim().isNotEmpty).toList();
  }

  Future<void> insertMailAttachment(
    int mailId,
    String path,
    String kind,
  ) async {
    await (await db).insert('mail_attachments', {
      'mail_id': mailId,
      'path': path,
      'kind': kind,
    });
  }

  /// 已导入或已扫描过的 uid 集合。
  /// 无票据附件的普通邮件也要记录，否则每次都会重复占用最新 50 封的同步批次。
  Future<Set<int>> existingMailUids() async {
    final rows = await (await db).rawQuery('''
SELECT uid FROM mails
UNION
SELECT uid FROM mail_scanned
''');
    return rows.map((r) => r['uid'] as int).toSet();
  }

  Future<void> markMailScanned(int uid) async {
    await (await db).insert('mail_scanned', {
      'uid': uid,
    }, conflictAlgorithm: ConflictAlgorithm.ignore);
  }

  /// 收件箱列表（新→旧）
  Future<List<Map<String, Object?>>> listMails() async {
    return (await db).rawQuery('''
SELECT m.*, COUNT(a.id) AS att_count,
  (SELECT COUNT(*) FROM mail_attachments a2 WHERE a2.mail_id = m.id AND a2.kind = 'detail') AS itin_count
FROM mails m LEFT JOIN mail_attachments a ON a.mail_id = m.id
GROUP BY m.id ORDER BY m.received_at DESC
''');
  }

  Future<List<Map<String, Object?>>> mailAttachments(int mailId) async {
    return (await db).query(
      'mail_attachments',
      where: 'mail_id = ?',
      whereArgs: [mailId],
      orderBy: 'id ASC',
    );
  }

  Future<void> markMailImported(int mailId) async {
    await (await db).update(
      'mails',
      {'imported': 1},
      where: 'id = ?',
      whereArgs: [mailId],
    );
  }

  Future<void> deleteMail(int mailId) async {
    await (await db).delete('mails', where: 'id = ?', whereArgs: [mailId]);
  }

  // ---------------- 邮件删除记录 / 重置 ----------------

  /// 标记邮件为「已删除」（同步时跳过，避免滑动删除后再次被拉回）
  Future<void> markMailDeleted(int uid) async {
    await (await db).insert('mail_deleted', {
      'uid': uid,
    }, conflictAlgorithm: ConflictAlgorithm.ignore);
  }

  Future<void> unmarkMailDeleted(int uid) async {
    await (await db).delete('mail_deleted', where: 'uid = ?', whereArgs: [uid]);
  }

  /// 已删除的邮件 uid 集合
  Future<Set<int>> deletedMailUids() async {
    final rows = await (await db).query('mail_deleted', columns: ['uid']);
    return rows.map((r) => r['uid'] as int).toSet();
  }

  /// 重置邮箱：清空本地邮件、附件、扫描与删除记录（不影响费用/项目数据）。
  /// 返回需要清理的附件文件路径。
  Future<List<String>> resetMailbox() async {
    final d = await db;
    return d.transaction((txn) async {
      final rows = await txn.query('mail_attachments', columns: ['path']);
      await txn.delete('mail_attachments');
      await txn.delete('mails');
      await txn.delete('mail_scanned');
      await txn.delete('mail_deleted');
      return rows.map((r) => r['path'] as String).toList();
    });
  }

  /// 测试专用：关闭连接并清空全部数据（仅单元测试使用）
  @visibleForTesting
  Future<void> resetForTest() async {
    final opened = _dbFuture;
    _dbFuture = null;
    try {
      final d = opened != null ? await opened : await _open();
      for (final table in const [
        'expenses',
        'projects',
        'mail_attachments',
        'mails',
        'mail_deleted',
        'mail_scanned',
      ]) {
        await d.delete(table);
      }
      await d.close();
    } catch (_) {}
  }
}
