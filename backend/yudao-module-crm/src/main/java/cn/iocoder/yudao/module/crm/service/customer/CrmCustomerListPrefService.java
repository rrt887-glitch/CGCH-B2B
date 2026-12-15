package cn.iocoder.yudao.module.crm.service.customer;

import java.util.Map;

/**
 * 客户列表「列设置」个人配置 Service：按登录用户保存字段顺序 / 显示隐藏 / 列宽。
 */
public interface CrmCustomerListPrefService {

    /** 获取该用户的列设置；没保存过返回空 Map */
    Map<String, Object> getConfig(Long userId);

    /** 保存该用户的列设置（整体覆盖） */
    void saveConfig(Long userId, Map<String, Object> config);

}
