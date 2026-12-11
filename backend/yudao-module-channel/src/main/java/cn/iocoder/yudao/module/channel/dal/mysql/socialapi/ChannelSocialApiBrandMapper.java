package cn.iocoder.yudao.module.channel.dal.mysql.socialapi;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.channel.dal.dataobject.socialapi.ChannelSocialApiBrandDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ChannelSocialApiBrandMapper extends BaseMapperX<ChannelSocialApiBrandDO> {

    /** 当前租户绑定的 SocialAPI brand（一个租户一行，主键就是 tenant_id） */
    default ChannelSocialApiBrandDO selectCurrent() {
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        return selectById(tenantId);
    }
}
