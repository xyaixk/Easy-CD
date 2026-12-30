-- 仅适用于 service_group 表尚未添加 nav_icon 的库。已有 varchar(2) 字段时改用 expand_service_group_nav_icon.sql。
ALTER TABLE `service_group`
  ADD COLUMN `nav_icon` varchar(4) NOT NULL DEFAULT '' COMMENT '导航图标，空值使用分组名称首字' AFTER `name`;
