package cn.iocoder.yudao.module.channel.dal.mysql.research;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.dal.dataobject.research.ChannelResearchDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ChannelResearchMapper extends BaseMapperX<ChannelResearchDO> {

    default PageResult<ChannelResearchDO> selectPage(PageParam req, Long customerId, Long clueId, Long userId) {
        return selectPage(req, customerId, clueId, userId, false);
    }

    default PageResult<ChannelResearchDO> selectPage(PageParam req, Long customerId, Long clueId, Long userId,
                                                     boolean onlyCustomer) {
        LambdaQueryWrapperX<ChannelResearchDO> q = new LambdaQueryWrapperX<ChannelResearchDO>()
                .eqIfPresent(ChannelResearchDO::getCustomerId, customerId).eqIfPresent(ChannelResearchDO::getClueId, clueId)
                .eqIfPresent(ChannelResearchDO::getUserId, userId)
                .orderByDesc(ChannelResearchDO::getId);
        if (onlyCustomer) {
            // ZHISHU-04：过滤营销/系统域名与品牌名，历史档案里只留真实客户
            q.apply("COALESCE(website, '') NOT REGEXP {0}", cn.iocoder.yudao.module.channel.service.research.ResearchNoise.sqlWebsitePattern());
            q.apply("COALESCE(company_name, '') NOT REGEXP {0}", cn.iocoder.yudao.module.channel.service.research.ResearchNoise.sqlCompanyPattern());
        }
        return selectPage(req, q);
    }

}
