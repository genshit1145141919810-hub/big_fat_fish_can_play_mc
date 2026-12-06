// 校验 tools/tasks/*.json 的回归用例格式（不启动游戏）。
//   node tools/check-tasks.cjs
// 检查项：JSON 能解析、name 唯一且是 kebab-case、setup 都是 / 或 .xd 开头的命令、
// goal 至少有一个字段、expect 里的动作都在动作白名单里、允许的 OP 前缀。
const fs = require('fs');
const path = require('path');

const dir = path.join(__dirname, 'tasks');
const OPS = new Set(['MINE', 'CRAFT', 'SMELT', 'PLACE', 'HUNT', 'DIG', 'EXPLORE', 'ARMOR']);
const files = fs.existsSync(dir) ? fs.readdirSync(dir).filter((f) => f.endsWith('.json')).sort() : [];
if (files.length === 0) {
  console.error('no task files under tools/tasks');
  process.exit(1);
}

let problems = 0;
const seen = new Set();
const rows = [];
for (const file of files) {
  const full = path.join(dir, file);
  let task;
  try {
    task = JSON.parse(fs.readFileSync(full, 'utf8'));
  } catch (e) {
    console.log(`✘ ${file}: JSON 解析失败 — ${e.message}`);
    problems++;
    continue;
  }
  const issues = [];
  if (!task.name) issues.push('缺 name');
  else {
    if (!/^[a-z0-9]+(-[a-z0-9]+)*$/.test(task.name)) issues.push(`name 不是 kebab-case：${task.name}`);
    if (seen.has(task.name)) issues.push(`name 重复：${task.name}`);
    seen.add(task.name);
  }
  if (!task.description) issues.push('缺 description');
  if (!Array.isArray(task.setup) || task.setup.length === 0) issues.push('setup 要非空数组');
  else {
    for (const cmd of task.setup) {
      if (typeof cmd !== 'string' || !(cmd.startsWith('/') || cmd.startsWith('.xd '))) {
        issues.push(`setup 里有不像命令的项：${JSON.stringify(cmd)}`);
      }
    }
  }
  const goal = task.goal || {};
  if (!goal.item && !goal.equipped) issues.push('goal 要有 item 或 equipped');
  if (goal.item && !/^[a-z0-9_]{2,48}$/.test(goal.item)) issues.push(`goal.item 不像物品 ID：${goal.item}`);
  if (goal.equipped && (!Array.isArray(goal.equipped) || goal.equipped.length !== 4)) {
    issues.push('goal.equipped 要是 4 件装备');
  }
  if (!Array.isArray(task.expect) || task.expect.length === 0) issues.push('expect 要非空数组');
  else {
    for (const step of task.expect) {
      const op = String(step).split(':')[0];
      if (!OPS.has(op)) issues.push(`expect 里有未知动作前缀：${step}`);
      if (op !== 'ARMOR' && String(step).split(':').length > 1 && !/^[a-z0-9_]{2,48}$/.test(String(step).split(':')[1])) {
        issues.push(`expect 里的物品 ID 不合法：${step}`);
      }
    }
  }
  if (typeof task.allowPartial !== 'boolean') issues.push('allowPartial 要有布尔值');
  if (issues.length === 0) {
    rows.push({ file, name: task.name, steps: task.expect.length });
    console.log(`✔ ${file}  (${task.name}, ${task.expect.length} 个期望步骤)`);
  } else {
    console.log(`✘ ${file}`);
    issues.forEach((i) => console.log(`    - ${i}`));
    problems += issues.length;
  }
}

console.log('');
console.log(`任务用例 ${rows.length}/${files.length} 个通过校验`);
if (problems > 0) {
  console.error(`发现 ${problems} 个问题`);
  process.exit(1);
}
console.log('TASKS OK');
