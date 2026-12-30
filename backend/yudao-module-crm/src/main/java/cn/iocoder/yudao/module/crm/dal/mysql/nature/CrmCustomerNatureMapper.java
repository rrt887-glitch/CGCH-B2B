package cn.iocoder.yudao.module.crm.dal.mysql.nature;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface CrmCustomerNatureMapper extends BaseMapperX<CrmCustomerNatureDO> {

    default List<CrmCustomerNatureDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<CrmCustomerNatureDO>()
                .orderByAsc(CrmCustomerNatureDO::getSort)
                .orderByAsc(CrmCustomerNatureDO::getId));
    }

    default CrmCustomerNatureDO selectByName(String name) {
        return selectOne(new LambdaQueryWrapperX<CrmCustomerNatureDO>()
                .eq(CrmCustomerNatureDO::getName, name)
                .last("LIMIT 1"));
    }

}
