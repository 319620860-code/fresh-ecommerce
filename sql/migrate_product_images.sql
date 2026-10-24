-- 一次性迁移：emoji 主图 → 本地真实图片路径（/products/*.jpg）
-- 只更新 main_image 仍为 emoji（非 / 或 http 开头）的行，可安全重复执行
UPDATE product SET main_image = '/products/apple.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/apple.jpg')
  WHERE name LIKE '%苹果%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/durian.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/durian.jpg')
  WHERE name LIKE '%榴莲%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/strawberry.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/strawberry.jpg')
  WHERE name LIKE '%草莓%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/blueberry.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/blueberry.jpg')
  WHERE name LIKE '%蓝莓%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/pear.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/pear.jpg')
  WHERE name LIKE '%香梨%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/lamb.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/lamb.jpg')
  WHERE name LIKE '%羔羊腿%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/egg.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/egg.jpg')
  WHERE name LIKE '%土鸡蛋%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/chicken.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/chicken.jpg')
  WHERE name LIKE '%清远鸡%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/shrimp.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/shrimp.jpg')
  WHERE name LIKE '%白虾%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/crab.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/crab.jpg')
  WHERE name LIKE '%大闸蟹%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/dumpling.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/dumpling.jpg')
  WHERE name LIKE '%虾饺%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/spinach.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/spinach.jpg')
  WHERE name LIKE '%菠菜%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/tomato.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/tomato.jpg')
  WHERE name LIKE '%西红柿%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';
UPDATE product SET main_image = '/products/milk.jpg',
  images = IF(images LIKE '/%' OR images LIKE 'http%', images, '/products/milk.jpg')
  WHERE name LIKE '%鲜牛奶%' AND main_image NOT LIKE '/%' AND main_image NOT LIKE 'http%';

SELECT id, name, main_image FROM product ORDER BY id;
