'use strict';
/**
 * 24 节气 + 当季时令品类映射（用于「节气推荐」活动引擎）。
 * 节气起始日采用公历近似固定日（演示 / 推荐场景足够稳定）。
 * 每个节气给出：季节、主题、时令关键词（用于匹配本店商品）、运营提示。
 */

const TERMS = [
  { name: '小寒', start: [1, 5],  season: 'WINTER', theme: '温补御寒', keywords: ['羊肉', '牛肉', '萝卜', '白菜', '柑橘', '菌菇'], tip: '天寒地冻，温补食材走俏' },
  { name: '大寒', start: [1, 20], season: 'WINTER', theme: '年货囤鲜', keywords: ['腊肉', '年糕', '橙子', '坚果', '菌菇', '白菜'], tip: '年关将至，囤货与礼盒需求上升' },
  { name: '立春', start: [2, 4],  season: 'SPRING', theme: '咬春尝鲜', keywords: ['春笋', '韭菜', '豆芽', '荠菜', '草莓', '菠菜'], tip: '万物始生，清爽时蔬受捧' },
  { name: '雨水', start: [2, 19], season: 'SPRING', theme: '春雨茵茵', keywords: ['菠菜', '芹菜', '蒜苗', '香椿', '樱桃', '莴笋'], tip: '春雨润物，绿叶菜旺销' },
  { name: '惊蛰', start: [3, 6],  season: 'SPRING', theme: '春雷唤醒', keywords: ['梨', '荠菜', '春笋', '芦笋', '莴笋', '草莓'], tip: '惊蛰吃梨，润肺时令' },
  { name: '春分', start: [3, 21], season: 'SPRING', theme: '平分春色', keywords: ['草莓', '菠菜', '苋菜', '豌豆', '芦笋', '芹菜'], tip: '春菜集中上市，尝鲜正当时' },
  { name: '清明', start: [4, 5],  season: 'SPRING', theme: '踏青食青', keywords: ['青团', '艾草', '香椿', '马兰头', '螺蛳', '春笋'], tip: '清明食青，踏青野餐需求旺' },
  { name: '谷雨', start: [4, 20], season: 'SPRING', theme: '雨生百谷', keywords: ['香椿', '春茶', '莴笋', '鲥鱼', '蚕豆', '芦笋'], tip: '采茶时节，鲜嫩春味尾声' },
  { name: '立夏', start: [5, 6],  season: 'SUMMER', theme: '夏令开胃', keywords: ['樱桃', '杨梅', '枇杷', '蚕豆', '蒜薹', '荔枝'], tip: '立夏尝三鲜，果味渐浓' },
  { name: '小满', start: [5, 21], season: 'SUMMER', theme: '苦夏清补', keywords: ['苦瓜', '黄瓜', '枇杷', '荔枝', '桑葚', '丝瓜'], tip: '小满苦菜秀，清热食材升温' },
  { name: '芒种', start: [6, 6],  season: 'SUMMER', theme: '忙于尝新', keywords: ['杨梅', '桃子', '青梅', '玉米', '丝瓜', '荔枝'], tip: '芒种煮梅，夏令水果旺季' },
  { name: '夏至', start: [6, 21], season: 'SUMMER', theme: '消暑纳凉', keywords: ['西瓜', '荔枝', '苦瓜', '绿豆', '番茄', '黄瓜'], tip: '夏至暑热，消暑瓜果爆量' },
  { name: '小暑', start: [7, 7],  season: 'SUMMER', theme: '三伏开胃', keywords: ['莲藕', '冬瓜', '丝瓜', '黄桃', '火龙果', '苦瓜'], tip: '入伏前后，清淡解暑走俏' },
  { name: '大暑', start: [7, 23], season: 'SUMMER', theme: '盛夏避暑', keywords: ['西瓜', '丝瓜', '苦瓜', '绿豆', '梨', '冬瓜'], tip: '一年最热，冰镇瓜果刚需' },
  { name: '立秋', start: [8, 8],  season: 'AUTUMN', theme: '贴秋膘',   keywords: ['鸭肉', '茄子', '葡萄', '南瓜', '梨', '莲藕'], tip: '立秋贴膘，肉禽与润燥果' },
  { name: '处暑', start: [8, 23], season: 'AUTUMN', theme: '暑去润燥', keywords: ['梨', '葡萄', '莲藕', '山药', '柚子', '南瓜'], tip: '处暑润燥，时令水果丰富' },
  { name: '白露', start: [9, 8],  season: 'AUTUMN', theme: '秋燥食养', keywords: ['龙眼', '梨', '番薯', '石榴', '栗子', '葡萄'], tip: '白露吃龙眼，润燥滋补' },
  { name: '秋分', start: [9, 23], season: 'AUTUMN', theme: '平分秋色', keywords: ['螃蟹', '石榴', '柚子', '板栗', '苹果', '葡萄'], tip: '秋分蟹肥，秋果丰盛' },
  { name: '寒露', start: [10, 8], season: 'AUTUMN', theme: '寒露秋深', keywords: ['柿子', '板栗', '山楂', '柑橘', '藕', '柚子'], tip: '寒露柿红，坚果薯类旺' },
  { name: '霜降', start: [10, 23], season: 'AUTUMN', theme: '秋末进补', keywords: ['柿子', '萝卜', '牛肉', '山药', '柚子', '板栗'], tip: '霜降进补，根茎与肉禽' },
  { name: '立冬', start: [11, 7], season: 'WINTER', theme: '入冬温补', keywords: ['羊肉', '萝卜', '白菜', '橙子', '菌菇', '坚果'], tip: '立冬补冬，温补食材起量' },
  { name: '小雪', start: [11, 22], season: 'WINTER', theme: '冬藏蓄能', keywords: ['腊肉', '白菜', '柑橘', '坚果', '红薯', '菌菇'], tip: '小雪腌腊，囤货需求升' },
  { name: '大雪', start: [12, 7], season: 'WINTER', theme: '隆冬暖食', keywords: ['羊肉', '火锅', '萝卜', '橙子', '菌菇', '白菜'], tip: '大雪进补，火锅食材热' },
  { name: '冬至', start: [12, 22], season: 'WINTER', theme: '数九暖冬', keywords: ['饺子', '汤圆', '羊肉', '柑橘', '坚果', '橙子'], tip: '冬至团圆，传统食俗旺' }
];

const SEASON_LABEL = { SPRING: '春', SUMMER: '夏', AUTUMN: '秋', WINTER: '冬' };

function md(date) {
  const d = new Date(date);
  return (d.getMonth() + 1) * 100 + d.getDate();
}

/** 返回当前所处节气（含下一节气名，用于展示区间） */
function currentTerm(now) {
  const cur = md(now);
  let hit = TERMS[0];
  for (const t of TERMS) {
    if (cur >= t.start[0] * 100 + t.start[1]) hit = t;
  }
  const idx = TERMS.indexOf(hit);
  const next = TERMS[(idx + 1) % TERMS.length];
  return Object.assign({}, hit, { nextName: next.name, seasonLabel: SEASON_LABEL[hit.season] });
}

module.exports = { TERMS, SEASON_LABEL, currentTerm };
