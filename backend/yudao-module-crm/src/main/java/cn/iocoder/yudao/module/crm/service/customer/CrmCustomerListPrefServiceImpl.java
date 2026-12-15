package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerListPrefDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerListPrefMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客户列表「列设置」个人配置 Service 实现类。
 */
@Service
@Validated
@Slf4j
public class CrmCustomerListPrefServiceImpl implements CrmCustomerListPrefService {

    /** 配置 JSON 上限：列设置很小，超过视为异常请求，避免往库里塞大文本 */
    private static final int MAX_CONFIG_LENGTH = 20_000;

    @Resource
    private CrmCustomerListPrefMapper customerListPrefMapper;

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> getConfig(Long userId) {
        CrmCustomerListPrefDO db = customerListPrefMapper.selectByUserId(userId);
        if (db == null || db.getConfig() == null || db.getConfig().isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = JsonUtils.parseObject(db.getConfig(), Map.class);
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception e) {
            log.warn("[getConfig][用户({}) 列设置解析失败，按默认列返回]", userId, e);
            return new LinkedHashMap<>();
        }
    }

    @Override
    public void saveConfig(Long userId, Map<String, Object> config) {
        Map<String, Object> safe = config == null ? new LinkedHashMap<>() : config;
        String json = JsonUtils.toJsonString(safe);
        if (json.length() > MAX_CONFIG_LENGTH) {
            throw new IllegalArgumentException("列设置内容过大");
        }
        CrmCustomerListPrefDO db = customerListPrefMapper.selectByUserId(userId);
        if (db == null) {
            customerListPrefMapper.insert(CrmCustomerListPrefDO.builder()
                    .userId(userId).config(json).build());
        } else {
            customerListPrefMapper.updateById(CrmCustomerListPrefDO.builder()
                    .id(db.getId()).userId(userId).config(json).build());
        }
    }

}
