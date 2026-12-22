package com.drwork.agent.model.langchain4j;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * 思考方言与数据库字符串列的映射: 库里存小写 code(与配置/接口一致), 空值 = 交给 base-url 自动识别。
 */
@Converter
public class ThinkingDialectConverter implements AttributeConverter<ThinkingDialect, String> {

    @Override
    public String convertToDatabaseColumn(ThinkingDialect attribute) {
        return attribute == null ? null : attribute.getCode();
    }

    @Override
    public ThinkingDialect convertToEntityAttribute(String dbData) {
        return ThinkingDialect.fromCode(dbData);
    }
}
