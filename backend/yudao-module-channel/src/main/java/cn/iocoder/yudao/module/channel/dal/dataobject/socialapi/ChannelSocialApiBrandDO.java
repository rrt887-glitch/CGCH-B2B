package cn.iocoder.yudao.module.channel.dal.dataobject.socialapi;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/**
 * SocialAPI 品牌：一个租户对应一个 brand，用于把消息/账号归到正确的客户。
 */
@TableName("channel_socialapi_brand")
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelSocialApiBrandDO extends BaseDO {

    /** 租户编号（一个租户一行） */
    @TableId
    private Long tenantId;

    /** SocialAPI 的 brand id */
    private String brandId;
}
