-- 仅适用于已添加 varchar(2) 类型 nav_icon 字段的旧库。
ALTER TABLE `service_group`
  MODIFY COLUMN `nav_icon` varchar(4) NOT NULL DEFAULT '' COMMENT '导航图标，空值使用分组名称首字';
