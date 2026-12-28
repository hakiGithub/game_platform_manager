package com.gameplatform.plugin.store.controller;

import com.gameplatform.common.result.Result;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.Asset;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledPackage;
import com.gameplatform.plugin.store.model.PluginStoreModels.InstalledView;
import com.gameplatform.plugin.store.model.PluginStoreModels.Source;
import com.gameplatform.plugin.store.model.PluginStoreOperation;
import com.gameplatform.plugin.store.service.PluginStoreOperationRegistry;
import com.gameplatform.plugin.store.service.PluginStorePackageService;
import com.gameplatform.plugin.store.service.PluginStoreSourceService;
import com.gameplatform.plugin.store.vo.PluginStoreViews.AssetListResponse;
import com.gameplatform.plugin.store.vo.PluginStoreViews.AssetView;
import com.gameplatform.plugin.store.vo.PluginStoreViews.InstalledPackageView;
import com.gameplatform.plugin.store.vo.PluginStoreViews.InstallPlanView;
import com.gameplatform.plugin.store.vo.PluginStoreViews.OperationView;
import com.gameplatform.plugin.store.vo.PluginStoreViews.SourceView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 平台插件商店 REST。读接口所有登录用户可用；所有写接口显式管理员校验，不能只靠隐藏按钮。
 */
@Tag(name = "平台插件商店", description = "多 GitHub/Gitee 源的平台 PF4J 插件资产与受管安装")
@RestController
@RequestMapping("/plugin-store")
@RequiredArgsConstructor
@Validated
public class PluginStoreController {

    private final PluginStoreSourceService sourceService;
    private final PluginStorePackageService packageService;
    private final PluginStoreOperationRegistry operationRegistry;

    @Operation(summary = "列出插件源")
    @GetMapping("/sources")
    public Result<List<SourceView>> listSources() {
        return Result.success(sourceService.listSources().stream().map(SourceView::of).toList());
    }

    @Operation(summary = "读取所选源的缓存资产")
    @GetMapping("/sources/{id}/assets")
    public Result<AssetListResponse> listAssets(@PathVariable String id) {
        Source source = sourceService.requireSource(id);
        List<Asset> assets = sourceService.listAssets(id);
        Set<String> installedAssetIds = new HashSet<>();
        for (InstalledView view : packageService.listInstalled()) {
            InstalledPackage pkg = view.pkg();
            if (pkg.assetId() != null) {
                installedAssetIds.add(pkg.assetId());
            }
        }
        List<AssetView> views = assets.stream()
                .map(a -> AssetView.of(a, installedAssetIds.contains(a.id())))
                .toList();
        return Result.success(new AssetListResponse(SourceView.of(source), views));
    }

    @Operation(summary = "列出商店管理的已安装插件包")
    @GetMapping("/installed")
    public Result<List<InstalledPackageView>> listInstalled() {
        return Result.success(packageService.listInstalled().stream().map(InstalledPackageView::of).toList());
    }

    @Operation(summary = "查询插件商店操作")
    @GetMapping("/operations/{id}")
    public Result<OperationView> getOperation(@PathVariable String id) {
        PluginStoreOperation op = operationRegistry.get(id);
        return op == null ? Result.fail("插件商店操作不存在或已过期，请重新发起")
                : Result.success(OperationView.of(op));
    }

    @Operation(summary = "列出尚未结束的插件商店操作")
    @GetMapping("/operations/active")
    public Result<List<OperationView>> activeOperations() {
        return Result.success(operationRegistry.active().stream().map(OperationView::of).toList());
    }

    @Operation(summary = "添加插件源")
    @PostMapping("/sources")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<SourceView> createSource(@RequestBody SourceRequest request) {
        Source source = sourceService.createSource(request.name(), request.repoUrl(), request.token());
        return Result.success(SourceView.of(source));
    }

    @Operation(summary = "编辑插件源（候选校验成功才替换）")
    @PutMapping("/sources/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<SourceView> updateSource(@PathVariable String id, @RequestBody SourceRequest request) {
        Source source = sourceService.updateSource(id, request.name(), request.repoUrl(), request.token(),
                Boolean.TRUE.equals(request.clearToken()));
        return Result.success(SourceView.of(source));
    }

    @Operation(summary = "刷新插件源目录快照")
    @PostMapping("/sources/{id}/refresh")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<SourceView> refreshSource(@PathVariable String id) {
        return Result.success(SourceView.of(sourceService.refreshSource(id)));
    }

    @Operation(summary = "禁用插件源")
    @PostMapping("/sources/{id}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> disableSource(@PathVariable String id) {
        sourceService.setEnabled(id, false);
        return Result.success();
    }

    @Operation(summary = "启用插件源")
    @PostMapping("/sources/{id}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> enableSource(@PathVariable String id) {
        sourceService.setEnabled(id, true);
        return Result.success();
    }

    @Operation(summary = "删除插件源（已安装包不受影响）")
    @DeleteMapping("/sources/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> deleteSource(@PathVariable String id) {
        sourceService.deleteSource(id);
        return Result.success();
    }

    @Operation(summary = "获取资产安装计划（NEW 或 REPLACES 与现有状态指纹）")
    @GetMapping("/assets/{assetId}/install-plan")
    public Result<InstallPlanView> installPlan(@PathVariable String assetId) {
        return Result.success(InstallPlanView.of(packageService.getInstallPlan(assetId)));
    }

    @Operation(summary = "安装或切换到一个经目录校验有效的平台插件包")
    @PostMapping("/assets/{assetId}/install")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<OperationView> installAsset(@PathVariable String assetId,
                                               @RequestBody(required = false) InstallRequest request,
                                               Authentication authentication) {
        boolean confirmReplace = request != null && Boolean.TRUE.equals(request.confirmReplace());
        String fingerprint = request == null ? null : request.confirmationFingerprint();
        PluginStoreOperation op = packageService.submitInstall(assetId, confirmReplace, fingerprint,
                username(authentication));
        return Result.success(OperationView.of(op));
    }

    @Operation(summary = "包级卸载商店安装的插件（保留业务数据与历史）")
    @PostMapping("/installed/{pluginId}/uninstall")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<OperationView> uninstall(@PathVariable String pluginId, Authentication authentication) {
        PluginStoreOperation op = packageService.submitUninstall(pluginId, username(authentication));
        return Result.success(OperationView.of(op));
    }

    @ExceptionHandler(PluginStoreException.class)
    public Result<Void> handleStoreException(PluginStoreException e) {
        return Result.fail(e.getMessage());
    }

    private static String username(Authentication authentication) {
        return authentication == null || authentication.getName() == null ? "SYSTEM" : authentication.getName();
    }

    public record SourceRequest(String name, @NotBlank String repoUrl, String token, Boolean clearToken) {
    }

    public record InstallRequest(Boolean confirmReplace, String confirmationFingerprint) {
    }
}
