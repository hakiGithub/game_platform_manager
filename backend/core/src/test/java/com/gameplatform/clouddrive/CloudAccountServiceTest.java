package com.gameplatform.clouddrive;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.clouddrive.extension.CloudAccountResource;
import com.gameplatform.clouddrive.extension.CloudAccountSpec;
import com.gameplatform.common.exception.BusinessException;
import com.gameplatform.plugin.extension.ExtensionClient;
import com.gameplatform.util.AesUtil;
import com.haki.clouddrive.core.account.OpenListSyncService.SyncReport;
import com.haki.clouddrive.core.account.OpenListSyncService.SyncResult;
import com.haki.clouddrive.core.domain.AccountSource;
import com.haki.clouddrive.core.domain.CloudAccount;
import com.haki.clouddrive.core.domain.Mount;
import com.haki.clouddrive.core.error.CredentialInvalidException;
import com.haki.clouddrive.core.model.QuotaInfo;
import com.haki.clouddrive.sdk.CloudDriveClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 云盘账号服务单元测试（ADR-0024）：表为权威源、引擎同步、失败回滚与状态回写。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@ExtendWith(MockitoExtension.class)
class CloudAccountServiceTest {

    @Mock
    private ExtensionClient hostExtensionClient;
    @Mock
    private CloudDriveClient client;

    private CloudAccountService service;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = new CloudAccountService(hostExtensionClient, client, objectMapper);
    }

    private CloudAccountResource resource(String name, String providerType, String settingsJson) {
        CloudAccountSpec spec = new CloudAccountSpec();
        spec.setProviderType(providerType);
        spec.setSettingsCipher(settingsJson == null ? null : settingsJson); // 测试直塞，不走 AesUtil
        CloudAccountResource res = new CloudAccountResource();
        res.setName(name);
        res.setSpec(spec);
        res.setStatus(CloudAccountService.STATUS_HEALTHY);
        return res;
    }

    private CloudAccount sdkAccount(String id, String name) {
        return new CloudAccount(id, name, "cloud189", "{}",
                com.haki.clouddrive.core.domain.HealthStatus.HEALTHY, null, null,
                Instant.now(), Instant.now());
    }

    @Test
    void createDuplicateNameRejected() {
        when(hostExtensionClient.get(CloudAccountResource.class, "dup")).thenReturn(
                Optional.of(resource("dup", "cloud189", null)));
        assertThatThrownBy(() -> service.create("dup", "cloud189", "{}", null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("已存在");
    }

    @Test
    void createRollsBackTableWhenEngineRejectsCredential() throws Exception {
        when(hostExtensionClient.get(CloudAccountResource.class, "quark1")).thenReturn(Optional.empty());
        when(client.settingsClass("quark")).thenReturn(
                (Class) com.haki.clouddrive.provider.quark.QuarkSettings.class);
        when(client.listAccounts()).thenReturn(List.of());
        when(client.addAccount(anyString(), anyString(), any())).thenThrow(
                new CredentialInvalidException("quark", "401"));

        assertThatThrownBy(() -> service.create(
                "quark1", "quark", "{\"cookie\":\"aVeryLongCookieValue123\",\"rootPath\":\"/\"}", null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("凭证无效");

        // 引擎接入失败必须回滚扩展表，不留半状态
        verify(hostExtensionClient).delete(CloudAccountResource.class, "quark1");
    }

    @Test
    void createStoresCipherAndHintAndMountsDefaultPath() throws Exception {
        when(hostExtensionClient.get(CloudAccountResource.class, "quark1")).thenReturn(Optional.empty());
        when(client.settingsClass("quark")).thenReturn(
                (Class) com.haki.clouddrive.provider.quark.QuarkSettings.class);
        when(client.listAccounts()).thenReturn(List.of());
        when(client.addAccount(eq("quark1"), eq("quark"), any())).thenReturn(sdkAccount("a1", "quark1"));
        when(client.listMounts()).thenReturn(List.of());

        service.create("quark1", "quark",
                "{\"cookie\":\"aVeryLongCookieValue123\",\"rootPath\":\"/\"}", "主号", null);

        ArgumentCaptor<CloudAccountResource> captor = ArgumentCaptor.forClass(CloudAccountResource.class);
        verify(hostExtensionClient).create(captor.capture());
        CloudAccountSpec spec = captor.getValue().getSpec();
        // 密文不等于明文；脱敏提示只含尾 4 位
        assertThat(spec.getSettingsCipher()).isNotEqualTo("{\"cookie\":\"aVeryLongCookieValue123\",\"rootPath\":\"/\"}");
        assertThat(spec.getCredentialHint()).isEqualTo("****e123");
        // 默认挂载 /{providerType}/{name}
        verify(client).createMount("a1", "/quark/quark1", "/");
    }

    @Test
    void verifyMarksUnhealthyWhenProbeFails() throws Exception {
        CloudAccountResource res = resource("q1", "cloud189", "{\"ssonCookie\":\"x\",\"rootFolderId\":\"-11\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "q1")).thenReturn(Optional.of(res));
        when(client.settingsClass("cloud189")).thenReturn(
                (Class) com.haki.clouddrive.provider.cloud189.Cloud189Settings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "q1")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "q1"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "q1")));
        when(client.verifyAccount("a1")).thenThrow(new CredentialInvalidException("cloud189", "x"));

        assertThatThrownBy(() -> service.verify("q1")).isInstanceOf(BusinessException.class);
        verify(hostExtensionClient).updateStatus(CloudAccountResource.class, "q1",
                CloudAccountService.STATUS_UNHEALTHY);
    }

    @Test
    void verifyMarksUnhealthyWhenSdkReportsUnhealthy() throws Exception {
        // SDK 的探活不抛异常、只标记 UNHEALTHY（cloud189 假 Cookie 实测行为）
        CloudAccountResource res = resource("q1", "cloud189", "{\"ssonCookie\":\"x\",\"rootFolderId\":\"-11\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "q1")).thenReturn(Optional.of(res));
        when(client.settingsClass("cloud189")).thenReturn(
                (Class) com.haki.clouddrive.provider.cloud189.Cloud189Settings.class);
        CloudAccount unhealthy = new CloudAccount("a1", "q1", "cloud189", "{}",
                com.haki.clouddrive.core.domain.HealthStatus.UNHEALTHY, "credential invalid", null,
                Instant.now(), Instant.now());
        when(client.listAccounts()).thenReturn(List.of(unhealthy));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(unhealthy);
        when(client.getAccount("a1")).thenReturn(Optional.of(unhealthy));
        when(client.verifyAccount("a1")).thenReturn(unhealthy);

        assertThatThrownBy(() -> service.verify("q1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("credential invalid");
        verify(hostExtensionClient).updateStatus(CloudAccountResource.class, "q1",
                CloudAccountService.STATUS_UNHEALTHY);
    }

    @Test
    void deleteRemovesMountThenAccountThenTable() {
        CloudAccountResource res = resource("q1", "cloud189", null);
        when(hostExtensionClient.get(CloudAccountResource.class, "q1")).thenReturn(Optional.of(res));
        Mount mount = new Mount("m1", "a1", "/cloud189/q1", "/", true, null, Instant.now());
        when(client.listMounts()).thenReturn(List.of(mount));
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "q1")));

        service.delete("q1");

        verify(client).deleteMount("m1");
        verify(client).removeAccount("a1");
        verify(hostExtensionClient).delete(CloudAccountResource.class, "q1");
    }

    @Test
    void updateDisplayPersistsThroughExtensionClient() {
        CloudAccountResource res = resource("q1", "cloud189", null);
        res.getSpec().setDisplayName("主号");
        res.getSpec().setRemark("生产盘");
        when(hostExtensionClient.get(CloudAccountResource.class, "q1")).thenReturn(Optional.of(res));

        CloudAccountResource updated = service.updateDisplay(res);

        assertThat(updated).isSameAs(res);
        verify(hostExtensionClient).update(res);
    }

    @Test
    void quotaDelegatesToSdkAccount() throws Exception {
        CloudAccountResource res = resource("q1", "cloud189", "{\"ssonCookie\":\"x\",\"rootFolderId\":\"-11\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "q1")).thenReturn(Optional.of(res));
        when(client.settingsClass("cloud189")).thenReturn(
                (Class) com.haki.clouddrive.provider.cloud189.Cloud189Settings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "q1")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "q1"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "q1")));
        when(client.quota("a1")).thenReturn(new QuotaInfo(100, 10));

        assertThat(service.quota("q1")).isEqualTo(new QuotaInfo(100, 10));
        verify(hostExtensionClient, never()).updateStatus(any(), anyString(), anyString());
    }

    @Test
    void unsupportedProviderTypeRejected() {
        when(hostExtensionClient.get(CloudAccountResource.class, "x")).thenReturn(Optional.empty());
        when(client.settingsClass("nope")).thenReturn(null);
        assertThatThrownBy(() -> service.create("x", "nope", "{}", null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不支持的 Provider");
    }

    @Test
    void malformedSettingsJsonRejected() {
        when(hostExtensionClient.get(CloudAccountResource.class, "x")).thenReturn(Optional.empty());
        when(client.settingsClass("cloud189")).thenReturn(
                (Class) com.haki.clouddrive.provider.cloud189.Cloud189Settings.class);
        assertThatThrownBy(() -> service.create("x", "cloud189", "not-json", null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("凭证格式错误");
    }

    @Test
    void mountPathDerivesFromProviderTypeAndName() {
        assertThat(service.mountPath(resource("main", "quark", null))).isEqualTo("/quark/main");
    }

    @Test
    void cloud189FolderChildUsesPathValueForNextBrowsingStep() throws Exception {
        CloudAccountResource res = resource("live-189", "cloud189",
                "{\"ssonCookie\":\"x\",\"rootFolderId\":\"-11\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "live-189"))
                .thenReturn(Optional.of(res));
        when(client.settingsClass("cloud189")).thenReturn(
                (Class) com.haki.clouddrive.provider.cloud189.Cloud189Settings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "live-189")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "live-189"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "live-189")));
        when(client.describeProvider("cloud189")).thenReturn(Optional.of(
                new com.haki.clouddrive.core.provider.ProviderDescriptor("天翼", java.util.Set.of("cloud189"),
                        null)));
        when(client.listAccountFolders("a1", "/")).thenReturn(List.of(
                com.haki.clouddrive.core.model.CloudObject.directory("-11", "maps", "/maps")));
        when(client.listAccountFolders("a1", "/maps")).thenReturn(List.of(
                com.haki.clouddrive.core.model.CloudObject.directory("123456", "coop", "/maps/coop")));

        Map<String, Object> root = service.listFolders("live-189", "/");
        assertThat(root.get("folders").toString()).contains("value=/maps");

        Map<String, Object> child = service.listFolders("live-189", "/maps");
        assertThat(child.get("path")).isEqualTo("/maps");
        assertThat(child.get("folders").toString()).contains("coop");
        verify(client).listAccountFolders("a1", "/maps");
    }

    @Test
    void cloud189FolderListingKeepsIdAndPathSeparateAndAcceptsOnlyPath() throws Exception {
        CloudAccountResource res = resource("live-189", "cloud189",
                "{\"ssonCookie\":\"x\",\"rootFolderId\":\"-11\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "live-189"))
                .thenReturn(Optional.of(res));
        when(client.settingsClass("cloud189")).thenReturn(
                (Class) com.haki.clouddrive.provider.cloud189.Cloud189Settings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "live-189")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "live-189"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "live-189")));
        when(client.describeProvider("cloud189")).thenReturn(Optional.of(
                new com.haki.clouddrive.core.provider.ProviderDescriptor("天翼", java.util.Set.of("cloud189"),
                        com.haki.clouddrive.core.provider.SettingsSchema.of(
                                com.haki.clouddrive.provider.cloud189.Cloud189Settings.class))));
        when(client.listAccountFolders("a1", "/")).thenReturn(List.of(
                com.haki.clouddrive.core.model.CloudObject.directory("-11", "maps", "/maps")));

        Map<String, Object> root = service.listFolders("live-189", "/");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> folders = (List<Map<String, Object>>) root.get("folders");
        assertThat(folders).singleElement().satisfies(item -> {
            assertThat(item.get("id")).isEqualTo("-11");
            assertThat(item.get("path")).isEqualTo("/maps");
            assertThat(item.get("value")).isEqualTo("/maps");
        });
        assertThat(root.get("rootField")).isEqualTo("rootFolderId");
        assertThat(root.get("idBased")).isEqualTo(true);
        verify(client).listAccountFolders("a1", "/");
    }

    @Test
    void applyRootDirForCloud189ResolvesIdToProviderRootWithoutUsingIdAsPath() throws Exception {
        CloudAccountResource res = resource("live-189", "cloud189",
                "{\"ssonCookie\":\"x\",\"rootFolderId\":\"-11\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "live-189"))
                .thenReturn(Optional.of(res));
        when(client.settingsClass("cloud189")).thenReturn(
                (Class) com.haki.clouddrive.provider.cloud189.Cloud189Settings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "live-189")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "live-189"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "live-189")));
        when(client.describeProvider("cloud189")).thenReturn(Optional.of(
                new com.haki.clouddrive.core.provider.ProviderDescriptor("天翼", java.util.Set.of("cloud189"),
                        com.haki.clouddrive.core.provider.SettingsSchema.of(
                                com.haki.clouddrive.provider.cloud189.Cloud189Settings.class))));
        when(client.listAccountFolders("a1", "/")).thenReturn(List.of(
                com.haki.clouddrive.core.model.CloudObject.directory("-11", "maps", "/maps")));
        when(client.listMounts()).thenReturn(List.of());

        service.applyRootDir("live-189", "/maps");

        assertThat(res.getSpec().getRootPath()).isEqualTo("/maps");
        assertThat(AesUtil.decrypt(res.getSpec().getSettingsCipher())).contains("\"rootFolderId\":\"-11\"");
        verify(client).createMount("a1", "/cloud189/live-189", "-11");
        verify(client, never()).createMount(eq("a1"), eq("/cloud189/live-189"), eq("/maps"));
        verify(client, never()).listAccountFolders("a1", "-11");
    }

    @Test
    void pathProviderAppliesRootPathWithoutIdResolutionAndKeepsPathValue() throws Exception {
        CloudAccountResource res = resource("quark-main", "quark",
                "{\"cookie\":\"x\",\"rootPath\":\"/\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "quark-main"))
                .thenReturn(Optional.of(res));
        when(client.settingsClass("quark")).thenReturn(
                (Class) com.haki.clouddrive.provider.quark.QuarkSettings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "quark-main")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "quark-main"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "quark-main")));
        when(client.describeProvider("quark")).thenReturn(Optional.of(
                new com.haki.clouddrive.core.provider.ProviderDescriptor("夸克", java.util.Set.of("quark"),
                        com.haki.clouddrive.core.provider.SettingsSchema.of(
                                com.haki.clouddrive.provider.quark.QuarkSettings.class))));
        when(client.listMounts()).thenReturn(List.of());

        service.applyRootDir("quark-main", "/maps");

        assertThat(res.getSpec().getRootPath()).isEqualTo("/maps");
        assertThat(AesUtil.decrypt(res.getSpec().getSettingsCipher())).contains("\"rootPath\":\"/maps\"");
        verify(client).createMount("a1", "/quark/quark-main", "/maps");
        verify(client, never()).listAccountFolders(anyString(), anyString());
    }

    @Test
    void syncToEngineRecreatesMountWhenPersistedRootPathDiffers() throws Exception {
        CloudAccountResource res = resource("quark-main", "quark",
                "{\"cookie\":\"x\",\"rootPath\":\"/maps\"}");
        res.getSpec().setRootPath("/maps");
        when(client.settingsClass("quark")).thenReturn(
                (Class) com.haki.clouddrive.provider.quark.QuarkSettings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "quark-main")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "quark-main"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "quark-main")));
        when(client.describeProvider("quark")).thenReturn(Optional.of(
                new com.haki.clouddrive.core.provider.ProviderDescriptor("夸克", java.util.Set.of("quark"),
                        com.haki.clouddrive.core.provider.SettingsSchema.of(
                                com.haki.clouddrive.provider.quark.QuarkSettings.class))));
        when(client.listMounts()).thenReturn(List.of(
                new Mount("m1", "a1", "/quark/quark-main", "/", true, null, Instant.now())));

        service.syncToEngine(res);

        verify(client).deleteMount("m1");
        verify(client).createMount("a1", "/quark/quark-main", "/maps");
    }

    @Test
    void unsupportedIdProviderSubdirRootFailsClosedBeforeMountMutation() throws Exception {
        CloudAccountResource res = resource("aliyun-main", "aliyun",
                "{\"accessToken\":\"x\",\"rootFolderId\":\"root\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "aliyun-main"))
                .thenReturn(Optional.of(res));
        when(client.describeProvider("aliyun")).thenReturn(Optional.of(
                new com.haki.clouddrive.core.provider.ProviderDescriptor("阿里云盘", java.util.Set.of("aliyun"),
                        com.haki.clouddrive.core.provider.SettingsSchema.of(
                                com.haki.clouddrive.provider.aliyun.AliyunSettings.class))));

        assertThatThrownBy(() -> service.applyRootDir("aliyun-main", "/maps"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("尚不支持");

        verify(client, never()).createMount(anyString(), anyString(), anyString());
        verify(hostExtensionClient, never()).update(any());
        verify(hostExtensionClient, never()).updateStatus(any(), anyString(), anyString());
    }

    @Test
    void yun139SubdirResolvesFolderIdAndAppliesRootPath() throws Exception {
        CloudAccountResource res = resource("mobile-main", "yun139",
                "{\"authorization\":\"token\",\"rootFolderId\":\"/\"}");
        when(hostExtensionClient.get(CloudAccountResource.class, "mobile-main"))
                .thenReturn(Optional.of(res));
        when(client.settingsClass("yun139")).thenReturn(
                (Class) com.haki.clouddrive.provider.yun139.Yun139Settings.class);
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "mobile-main")));
        when(client.replaceSettings(eq("a1"), any())).thenReturn(sdkAccount("a1", "mobile-main"));
        when(client.getAccount("a1")).thenReturn(Optional.of(sdkAccount("a1", "mobile-main")));
        when(client.describeProvider("yun139")).thenReturn(Optional.of(
                new com.haki.clouddrive.core.provider.ProviderDescriptor("移动云盘 139",
                        java.util.Set.of("yun139"),
                        com.haki.clouddrive.core.provider.SettingsSchema.of(
                                com.haki.clouddrive.provider.yun139.Yun139Settings.class))));
        when(client.listAccountFolders("a1", "/")).thenReturn(List.of(
                com.haki.clouddrive.core.model.CloudObject.directory("fid-maps", "maps", "/maps")));
        when(client.listMounts()).thenReturn(List.of());

        service.applyRootDir("mobile-main", "/maps");

        assertThat(res.getSpec().getRootPath()).isEqualTo("/maps");
        // ID 型 Provider 不把路径写进 settings；仍保持根哨兵
        assertThat(AesUtil.decrypt(res.getSpec().getSettingsCipher())).contains("\"rootFolderId\":\"/\"");
        verify(client).createMount("a1", "/yun139/mobile-main", "fid-maps");
        verify(hostExtensionClient).updateStatus(CloudAccountResource.class, "mobile-main",
                CloudAccountService.STATUS_HEALTHY);
    }

    @Test
    void syncedAccountRejectsManualCredentialAndRootDirEdits() throws Exception {
        CloudAccountResource res = resource("quark_media", "quark", null);
        res.getSpec().setSource(CloudAccountService.SOURCE_OPENLIST_SYNC);
        res.getSpec().setSourceId("agg-1");
        when(hostExtensionClient.get(CloudAccountResource.class, "quark_media"))
                .thenReturn(Optional.of(res));

        assertThatThrownBy(() -> service.replaceCredential("quark_media", "{}"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("OpenList 同步维护");
        assertThatThrownBy(() -> service.applyRootDir("quark_media", "/maps"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("OpenList 同步维护");
        verify(client, never()).replaceSettings(anyString(), any());
        verify(client, never()).createMount(anyString(), anyString(), anyString());
    }

    @Test
    void verifySyncedAccountUsesSdkCopyWithoutReplacingSettings() throws Exception {
        CloudAccountResource res = resource("quark_media", "quark", null);
        res.getSpec().setSource(CloudAccountService.SOURCE_OPENLIST_SYNC);
        res.getSpec().setSourceId("agg-1");
        when(hostExtensionClient.get(CloudAccountResource.class, "quark_media"))
                .thenReturn(Optional.of(res));
        when(client.listAccounts()).thenReturn(List.of(sdkAccount("a1", "quark_media")));
        when(client.verifyAccount("a1")).thenReturn(sdkAccount("a1", "quark_media"));

        service.verify("quark_media");

        verify(client, never()).replaceSettings(anyString(), any());
        verify(hostExtensionClient).updateStatus(CloudAccountResource.class, "quark_media",
                CloudAccountService.STATUS_HEALTHY);
    }

    @Test
    void mirrorSyncReportPersistsReadOnlyMirrorWithActualMountPath() {
        when(hostExtensionClient.get(CloudAccountResource.class, "quark_media"))
                .thenReturn(Optional.empty());
        SyncResult created = new SyncResult("/quark_media", "Quark", "work", "quark",
                "quark_media", "/quark_media", "created", null, "a1", "HEALTHY", null,
                "已创建挂载", "/media", "/media");
        SyncReport report = new SyncReport(1, 1, 0, 0, 0, List.of(created));

        service.mirrorSyncReport(report, "agg-1", false);

        ArgumentCaptor<CloudAccountResource> captor = ArgumentCaptor.forClass(CloudAccountResource.class);
        verify(hostExtensionClient).create(captor.capture());
        CloudAccountResource mirrored = captor.getValue();
        assertThat(mirrored.getName()).isEqualTo("quark_media");
        assertThat(mirrored.getSpec().getProviderType()).isEqualTo("quark");
        assertThat(mirrored.getSpec().getSource()).isEqualTo(CloudAccountService.SOURCE_OPENLIST_SYNC);
        assertThat(mirrored.getSpec().getSourceId()).isEqualTo("agg-1");
        assertThat(mirrored.getSpec().getMountPath()).isEqualTo("/quark_media");
        assertThat(mirrored.getSpec().getRootPath()).isEqualTo("/media");
        assertThat(mirrored.getSpec().getRootLabel()).isEqualTo("/media");
        assertThat(mirrored.getSpec().getSettingsCipher()).isEmpty();
        assertThat(mirrored.getStatus()).isEqualTo(CloudAccountService.STATUS_HEALTHY);
        // 同步镜像沿用 OpenList 的 mount_path，而不是默认 /quark/quark_media
        assertThat(service.mountPath(mirrored)).isEqualTo("/quark_media");
    }

    @Test
    void mirrorSyncReportDryRunDoesNotWrite() {
        SyncResult created = new SyncResult("/quark_media", "Quark", "work", "quark",
                "quark_media", "/quark_media", "created", null, "a1", "HEALTHY", null,
                "已创建挂载", "/", "/");
        service.mirrorSyncReport(new SyncReport(1, 1, 0, 0, 0, List.of(created)), "agg-1", true);
        verify(hostExtensionClient, never()).create(any());
        verify(hostExtensionClient, never()).update(any());
    }

    @Test
    void startupForSyncedAccountNeverReplacesCredentialAndFollowsSdkMount() throws Exception {
        CloudAccountResource res = resource("quark_media", "quark", null);
        res.getSpec().setSource(CloudAccountService.SOURCE_OPENLIST_SYNC);
        res.getSpec().setSourceId("agg-1");
        res.getSpec().setMountPath("/old_path");
        res.setStatus(CloudAccountService.STATUS_UNHEALTHY);
        CloudAccount sdk = new CloudAccount("a1", "quark_media", "quark", "sdk-cipher",
                com.haki.clouddrive.core.domain.HealthStatus.HEALTHY, null, Instant.now(),
                Instant.now(), Instant.now(), AccountSource.OPENLIST_SYNC, "agg-1");
        Mount mount = new Mount("m1", "a1", "/quark_media", "/media", "/media", true, null, Instant.now());
        when(hostExtensionClient.listAll(CloudAccountResource.class)).thenReturn(List.of(res));
        when(hostExtensionClient.get(CloudAccountResource.class, "quark_media"))
                .thenReturn(Optional.of(res));
        when(client.listAccounts()).thenReturn(List.of(sdk));
        when(client.listMounts()).thenReturn(List.of(mount));

        service.syncOnStartup();

        verify(client, never()).replaceSettings(anyString(), any());
        verify(hostExtensionClient, never()).create(any());
        verify(hostExtensionClient).update(res);
        assertThat(res.getStatus()).isEqualTo(CloudAccountService.STATUS_HEALTHY);
        assertThat(res.getSpec().getMountPath()).isEqualTo("/quark_media");
        assertThat(res.getSpec().getRootPath()).isEqualTo("/media");
        assertThat(res.getSpec().getRootLabel()).isEqualTo("/media");
    }
}
