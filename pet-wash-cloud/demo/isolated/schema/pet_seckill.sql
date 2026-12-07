
/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `coupon` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `title` varchar(64) NOT NULL COMMENT 'title',
  `discount_amount` decimal(10,2) NOT NULL COMMENT 'discount value',
  `threshold` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT 'min order amount',
  `price` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '购买价，0=免费',
  `total_stock` int NOT NULL COMMENT 'total stock',
  `start_time` datetime NOT NULL,
  `end_time` datetime NOT NULL,
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1=on 0=off',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='seckill coupon definition';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_coupon` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `coupon_id` bigint NOT NULL,
  `coupon_no` varchar(64) NOT NULL COMMENT 'unique coupon serial',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1=unused 2=used 3=expired',
  `pay_status` tinyint NOT NULL DEFAULT '0' COMMENT '0=待支付 1=已支付',
  `use_time` datetime DEFAULT NULL COMMENT '核销时间',
  `pay_time` datetime DEFAULT NULL COMMENT '支付时间',
  `order_no` varchar(64) DEFAULT NULL COMMENT '核销订单号',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_coupon` (`user_id`,`coupon_id`),
  UNIQUE KEY `uk_coupon_no` (`coupon_no`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='coupon owned by user';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mq_consume_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `biz_key` varchar(64) NOT NULL,
  `consumer_group` varchar(64) NOT NULL,
  `action` varchar(32) NOT NULL,
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz_group` (`biz_key`,`consumer_group`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='consume idempotent log';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mq_send_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `biz_key` varchar(64) NOT NULL,
  `topic` varchar(64) NOT NULL,
  `tag` varchar(64) NOT NULL,
  `payload` text NOT NULL,
  `status` tinyint NOT NULL DEFAULT '0' COMMENT '0=pending 1=success 2=failed',
  `retry_count` int NOT NULL DEFAULT '0',
  `error_msg` varchar(255) DEFAULT NULL,
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz_topic_tag` (`biz_key`,`topic`,`tag`),
  KEY `idx_status_time` (`status`,`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='local message table';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `reconcile_diff` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '涓婚敭',
  `biz_type` varchar(32) NOT NULL COMMENT '瀵硅处绫诲瀷锛欳OUPON_STOCK / ORDER_STOCK',
  `biz_key` varchar(64) NOT NULL COMMENT '涓氬姟閿?細鍒?ID / 璁㈠崟鍙',
  `expect_value` int NOT NULL COMMENT '鏁版嵁搴撶畻鍑虹殑鐞嗚?鍊',
  `actual_value` int NOT NULL COMMENT 'Redis 閲岀殑瀹為檯鍊',
  `diff` int NOT NULL COMMENT '宸?紓 = actual - expect锛堟?鏁?Redis 澶氾紝璐熸暟=Redis 灏戯級',
  `biz_date` date NOT NULL COMMENT '瀵硅处鏃ユ湡锛岀敤浜庨槻閲',
  `status` tinyint NOT NULL DEFAULT '0' COMMENT '0=寰呭?鐞?1=宸茶嚜鍔ㄤ慨姝?2=闇?汉宸',
  `remark` varchar(255) DEFAULT NULL COMMENT '澶勭悊璇存槑',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz_date` (`biz_type`,`biz_key`,`biz_date`),
  KEY `idx_status_date` (`status`,`biz_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='瀵硅处宸?紓琛';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `undo_log` (
  `branch_id` bigint NOT NULL,
  `xid` varchar(128) COLLATE utf8mb4_general_ci NOT NULL,
  `context` varchar(128) COLLATE utf8mb4_general_ci NOT NULL,
  `rollback_info` longblob NOT NULL,
  `log_status` int NOT NULL,
  `log_created` datetime(6) NOT NULL,
  `log_modified` datetime(6) NOT NULL,
  UNIQUE KEY `ux_undo_log` (`xid`,`branch_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

