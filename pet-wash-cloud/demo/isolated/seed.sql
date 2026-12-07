-- Fictional catalog only. No accounts, personal data or orders are copied from another database.
INSERT INTO pet_wash.dish
  (id,name,subtitle,category,price,duration_minutes,suit_for,includes,notice,description,status,stock_show)
VALUES
  (1,'小型犬基础洗护','到店清洁与日常护理','wash',68,45,'小型犬','洗澡|吹干|修甲|外耳清洁',
   '预约后以门店确认的可用时段为准。','用于本地演示的宠物洗护服务。','ON_SALE',100),
  (2,'猫咪专属洗护','独立空间与温和清洁','wash',118,70,'成年猫 / 短毛猫','清洁|吹干|修甲',
   '到店后由工作人员评估宠物状态。','用于本地演示的猫咪护理服务。','ON_SALE',100),
  (3,'大型犬全身洗护','全身清洁与毛发梳理','wash',168,90,'大型犬','洗澡|吹干|梳毛|修甲',
   '请提前说明体型及毛发情况。','用于本地演示的大型犬洗护服务。','ON_SALE',100),
  (4,'宠物精致美容','洗护与造型修剪','beauty',198,100,'小型犬 / 中型犬','洗澡|吹干|毛发修剪',
   '具体造型需与门店工作人员确认。','用于本地演示的美容服务。','ON_SALE',100),
  (5,'宠物局部清洁','足部与面部日常护理','care',38,25,'犬猫','脚掌清洁|面部清洁|修甲',
   '本项目不包含全身洗澡。','用于本地演示的局部护理服务。','ON_SALE',100),
  (6,'上门洗护服务（基础）','上门基础清洁','service',128,90,'小型犬 / 短毛猫','洗澡|吹干|修甲|外耳清洁',
   '上门预约须填写联系人、手机号及地址。','用于本地演示的上门服务。','ON_SALE',100);

INSERT INTO pet_inventory.stock_bucket(dish_id,bucket_no,quantity)
SELECT id,0,100 FROM pet_wash.dish;
