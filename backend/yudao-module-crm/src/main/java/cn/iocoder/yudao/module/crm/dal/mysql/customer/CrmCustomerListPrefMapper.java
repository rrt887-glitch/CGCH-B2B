package cn.iocoder.yudao.module.crm.dal.mysql.customer;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerListPrefDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CrmCustomerListPrefMapper extends BaseMapperX<CrmCustomerListPrefDO> {

    default CrmCustomerListPrefDO selectByUserId(Long userId) {
        return selectOne(new LambdaQueryWrapperX<CrmCustomerListPrefDO>()
                .eq(CrmCustomerListPrefDO::getUserId, userId)
                .last("LIMIT 1"));
    }

}
