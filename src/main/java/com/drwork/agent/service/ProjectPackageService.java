package com.drwork.agent.service;

import com.drwork.agent.agent.session.ProjectManager;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.ProjectDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * 创作项目整包导出/导入入口：校验项目存在后委托给导出器/导入器。
 * <p>
 * 导出包是可再次导入的 ZIP：{@code manifest.json}（项目信息与格式版本）、
 * {@code generations.json}（提示词/参数/状态）与 {@code files/}（结果文件、参考图、尾帧参考图）。
 * 只打包文件不打包记录的话，导入方无法还原提示词与参数，所以这里把「记录 + 文件」放在同一个包里。
 */
@Service
@RequiredArgsConstructor
public class ProjectPackageService {

    private final ProjectManager projectManager;
    private final ProjectPackageExporter exporter;
    private final ProjectPackageImporter importer;

    /** 把整个项目打包为临时 ZIP 文件，调用方负责在流结束后删除。 */
    public ProjectPackageModels.ExportPackage exportPackage(String projectId) {
        ProjectDTO project = projectManager.getProject(projectId);
        if (project == null) {
            throw new BusinessException(404, "项目不存在", "PROJECT_NOT_FOUND");
        }
        return exporter.export(project, projectManager.getGenerations(projectId));
    }

    /** 接收上传的 ZIP 并导入为新项目。 */
    public Mono<ProjectDTO> importPackage(FilePart file, String userId) {
        return importer.importPackage(file, userId);
    }
}
