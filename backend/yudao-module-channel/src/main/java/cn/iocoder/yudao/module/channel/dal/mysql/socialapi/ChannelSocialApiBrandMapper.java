package cn.iocoder.yudao.module.channel.dal.mysql.socialapi;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.channel.dal.dataobject.socialapi.ChannelSocialApiBrandDO;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ChannelSocialApiBrandMapper extends BaseMapperX<ChannelSocialApiBrandDO> {

    /** 当前租户绑定的 SocialAPI brand（一个租户一行，主键就是 tenant_id） */
    default ChannelSocialApiBrandDO selectCurrent() {
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        return selectById(tenantId);
    }

    /**
     * 清空指定租户的品牌映射（置空 brand_id，保留这一行）。
     * 不物理/逻辑删除：主键是 tenant_id，逻辑删除后同租户再连接时重建品牌会主键冲突；
     * 置空后下次「连接」会自动新建品牌并回填。
     */
    default int clearBrandMapping(Long tenantId) {
        return update(null, new LambdaUpdateWrapper<ChannelSocialApiBrandDO>()
                .set(ChannelSocialApiBrandDO::getBrandId, "")
                .eq(ChannelSocialApiBrandDO::getTenantId, tenantId));
    }
}
