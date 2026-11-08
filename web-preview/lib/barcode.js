'use strict';
/** 条码工具：69 + 8 位商品号/会员号 + Luhn 校验位（与 Java 侧同源） */

function luhnCheckDigit(base) {
  let sum = 0;
  let dbl = true;
  for (let i = base.length - 1; i >= 0; i--) {
    let d = Number(base[i]);
    if (dbl) {
      d *= 2;
      if (d > 9) d -= 9;
    }
    sum += d;
    dbl = !dbl;
  }
  return String((10 - (sum % 10)) % 10);
}

/** 生成 11 位条码：69 + 8 位编号（左补零）+ 校验位 */
function makeCode(id) {
  const base = '69' + String(Number(id) % 100000000).padStart(8, '0');
  return base + luhnCheckDigit(base);
}

/** Luhn 校验整串（含校验位） */
function luhnValid(digits) {
  let sum = 0;
  let dbl = false;
  for (let i = digits.length - 1; i >= 0; i--) {
    let d = Number(digits[i]);
    if (dbl) {
      d *= 2;
      if (d > 9) d -= 9;
    }
    sum += d;
    dbl = !dbl;
  }
  return sum % 10 === 0;
}

module.exports = { makeCode, luhnValid };
