package cn.iocoder.yudao.module.crm.dal.mysql.demandproduct;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import cn.iocoder.yudao.module.crm.dal.dataobject.demandproduct.CrmDemandProductDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface CrmDemandProductMapper extends BaseMapperX<CrmDemandProductDO> {

    default List<CrmDemandProductDO> selectOrderedList(boolean includeDisabled) {
        // 注意：orderByAsc 等链式方法返回父类型 LambdaQueryWrapper，声明成 X 类型会编译失败
        LambdaQueryWrapper<CrmDemandProductDO> q = new LambdaQueryWrapperX<CrmDemandProductDO>()
                .orderByAsc(CrmDemandProductDO::getSort)
                .orderByAsc(CrmDemandProductDO::getId);
        if (!includeDisabled) {
            q.eq(CrmDemandProductDO::getStatus, CrmDemandProductDO.STATUS_ENABLE);
        }
        return selectList(q);
    }

}
