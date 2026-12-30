package cn.iocoder.yudao.module.crm.dal.dataobject.nature;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.*;

/**
 * CRM 客户性质 DO（企业自定义、全员共享、单选，不预设默认选项）
 */
@TableName("crm_customer_nature")
@KeySequence("crm_customer_nature_seq")
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CrmCustomerNatureDO extends BaseDO {

    @TableId
    private Long id;

    private String name;

    private String color;

    private Integer sort;

}
