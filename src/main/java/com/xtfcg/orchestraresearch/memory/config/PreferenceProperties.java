package com.xtfcg.orchestraresearch.memory.config;

import lombok.Data;

/** 用户偏好配置：default-owner 为空时 GLOBAL 偏好回退 conversationId。 */
@Data
public class PreferenceProperties {

    private boolean enabled = true;
    private String defaultOwner = "";
}
