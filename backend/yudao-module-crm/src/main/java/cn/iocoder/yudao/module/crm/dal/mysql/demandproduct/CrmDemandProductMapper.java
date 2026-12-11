package cn.iocoder.yudao.module.crm.dal.mysql.demandproduct;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.crm.dal.dataobject.demandproduct.CrmDemandProductDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface CrmDemandProductMapper extends BaseMapperX<CrmDemandProductDO> {

    default List<CrmDemandProductDO> selectOrderedList(boolean includeDisabled) {
        LambdaQueryWrapperX<CrmDemandProductDO> q = new LambdaQueryWrapperX<CrmDemandProductDO>()
                .orderByAsc(CrmDemandProductDO::getSort)
                .orderByAsc(CrmDemandProductDO::getId);
        if (!includeDisabled) {
            q.eq(CrmDemandProductDO::getStatus, CrmDemandProductDO.STATUS_ENABLE);
        }
        return selectList(q);
    }

}
