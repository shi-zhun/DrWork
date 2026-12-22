package com.drwork.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 下拉选项(枚举下发): value 是稳定的逻辑码, label 是界面展示文案。
 * <p>枚举清单只在后端定义一份, 前端按接口渲染, 避免前后端各维护一份文案/取值。
 */
@Data
@AllArgsConstructor
@Schema(description = "下拉选项(枚举下发)")
public class OptionDTO {

    @Schema(description = "稳定取值", example = "deepseek")
    private String value;

    @Schema(description = "展示文案", example = "DeepSeek（reasoning_effort / thinking）")
    private String label;
}
