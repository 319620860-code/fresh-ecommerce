/** 条码工具：69 + 8 位编号 + Luhn 校验位（与后端同源） */
export function makeBarcode(id) {
  const base = '69' + String(Number(id) % 100000000).padStart(8, '0')
  return base + luhnCheckDigit(base)
}

function luhnCheckDigit(base) {
  let sum = 0
  let dbl = true
  for (let i = base.length - 1; i >= 0; i--) {
    let d = Number(base[i])
    if (dbl) {
      d *= 2
      if (d > 9) d -= 9
    }
    sum += d
    dbl = !dbl
  }
  return String((10 - (sum % 10)) % 10)
}
