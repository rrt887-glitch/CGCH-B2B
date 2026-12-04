-- 054：文件内容列 mediumblob → longblob，修 16MB 以上附件上传报 500
-- 背景：prod 的文件存储走数据库（/infra/file/4/get/…），infra_file_content.content 是 mediumblob，
--       最大 16,777,215 字节；而上传上限配的是 25MB，所以 16MB 起的附件在写库时失败，
--       前端只看到「系统异常（请求编号 …）」。
-- 处理：把 content 改成 longblob（4GB），上传上限仍由 Spring 的 max-file-size=25MB 控制。
-- 可重复执行。

SET NAMES utf8mb4;

SET @is_longblob := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE table_schema = DATABASE()
    AND table_name = 'infra_file_content'
    AND column_name = 'content'
    AND data_type = 'longblob'
);

SET @ddl := IF(@is_longblob = 0,
  'ALTER TABLE `infra_file_content` MODIFY COLUMN `content` longblob NOT NULL COMMENT ''文件内容''',
  'SELECT 1');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
