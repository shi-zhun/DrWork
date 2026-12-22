package com.drwork.agent.model.provider;

import com.drwork.agent.common.constant.ModelType;
import com.drwork.agent.dto.ImageRequest;
import com.drwork.agent.dto.ImageResponse;

/**
 * 图片模型提供者接口
 */
public interface ImageModelProvider {

    /** 逻辑主键: 内置=上游 model id; 自定义=custom:&lt;uuid&gt; */
    String getKey();

    /** 展示名(只展示, 不参与逻辑关联) */
    String getName();

    ModelType getType();

    String getLabel();

    String getProvider();

    /** 文生图 / 图生图 */
    ImageResponse generate(ImageRequest request);
}
