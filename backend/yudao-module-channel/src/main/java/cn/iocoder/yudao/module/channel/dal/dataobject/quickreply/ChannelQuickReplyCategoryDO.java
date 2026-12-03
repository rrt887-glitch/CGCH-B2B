package cn.iocoder.yudao.module.channel.dal.dataobject.quickreply;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.*;

/**
 * 话术库分类
 */
@TableName("channel_quick_reply_category")
@KeySequence("channel_quick_reply_category_seq")
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelQuickReplyCategoryDO extends TenantBaseDO {

    @TableId
    private Long id;

    /**
     * 分类名称（必填）
     */
    private String name;

    /**
     * 分类描述（选填）
     */
    private String description;

    /**
     * 排序，越小越靠前
     */
    private Integer sort;

    /**
     * 当前分类下可见话术数量（查询时填充）
     */
    @TableField(exist = false)
    private Integer count;

}
