package com.ft.plugin.garble;

/**
 * Configures mapping files and native debug symbols for one product flavor in {@code prodFlavors}.
 * Flavor settings take precedence over the defaults in {@link FTExtension}.
 */
public class ProductFlavorModel {

    /**
     * favor name
     */
    private final String name;
    /**
     * Whether to automatically upload map file
     */
    private Boolean autoUploadMap;
    /**
     * Whether to upload native debug symbol
     */
    private Boolean autoUploadNativeDebugSymbol;

    /**
     * datakit upload address
     */
    private String datakitUrl;
    /**
     * Workspace dataway token
     */
    private String datawayToken;
    /**
     * User access monitoring, application appid
     */
    private String appId;

    /**
     * zip
     */
    private String zipPath;

    /**
     * Whether to generate only sourcemap
     */
    private Boolean generateSourceMapOnly;

    /**
     * Application development environment
     */
    private String env;

    public ProductFlavorModel(String name) {
        this.name = name;
    }

    /** Returns the flavor name used to select these settings for a release variant. */
    public String getName() {
        return name;
    }

    /** Returns whether to include the obfuscation mapping file in the upload archive. */
    public Boolean isAutoUploadMap() {
        return autoUploadMap;
    }

    /** Returns whether to collect native debug symbols for the upload archive. */
    public Boolean isAutoUploadNativeDebugSymbol() {
        return autoUploadNativeDebugSymbol;
    }

    /** Returns the DataKit base URL for source map uploads. */
    public String getDatakitUrl() {
        return datakitUrl;
    }


    /** Returns the DataWay token for the workspace receiving the source map. */
    public String getDatawayToken() {
        return datawayToken;
    }

    /** Returns the RUM application ID associated with the source map. */
    public String getAppId() {
        return appId;
    }

    /** Returns the application environment sent with the source map. */
    public String getEnv() {
        return env;
    }

    private String nativeLibPath = "";

    /** Returns the directory to search for native libraries when collecting debug symbols. */
    public String getNativeLibPath() {
        return nativeLibPath;
    }

    /** Returns the output path of the source map archive, or null before the path is assigned. */
    public String getZipPath() {
        return zipPath;
    }

    /**
     * Sets the output path used by the packaging and upload tasks.
     *
     * @param zipPath path to the source map ZIP file
     */
    public void setZipPath(String zipPath) {
        this.zipPath = zipPath;
    }

    /** Returns whether to generate the source map archive without automatically uploading it. */
    public Boolean isGenerateSourceMapOnly() {
        return generateSourceMapOnly;
    }

    public void setFromFTExtension(FTExtension extension) {
        this.env = extension.env;
        this.appId = extension.appId;
        this.autoUploadNativeDebugSymbol = extension.autoUploadNativeDebugSymbol;
        this.autoUploadMap = extension.autoUploadMap;
        this.datakitUrl = extension.datakitUrl;
        this.datawayToken = extension.datawayToken;
        this.nativeLibPath = extension.nativeLibPath;
        this.generateSourceMapOnly = extension.generateSourceMapOnly;
    }

    /**
     * Merge {@link FTExtension} configuration with {@link ProductFlavorModel} parameter configuration, {@link ProductFlavorModel} configuration overrides
     * the configuration in {@link FTExtension}
     *
     * @param extension
     */

    public void mergeFTExtension(FTExtension extension) {
        if (this.env == null) {
            this.env = extension.env;
        }
        if (this.appId == null) {
            this.appId = extension.appId;
        }
        if (this.autoUploadMap == null) {
            this.autoUploadMap = extension.autoUploadMap;
        }
        if (this.autoUploadNativeDebugSymbol == null) {
            this.autoUploadNativeDebugSymbol = extension.autoUploadNativeDebugSymbol;
        }
        if (this.datakitUrl == null) {
            this.datakitUrl = extension.datakitUrl;
        }

        if (this.datawayToken == null) {
            this.datawayToken = extension.datawayToken;
        }

        if (isNullOrEmpty(this.nativeLibPath)) {
            this.nativeLibPath = extension.nativeLibPath;
        }
        if (this.generateSourceMapOnly == null) {
            this.generateSourceMapOnly = extension.generateSourceMapOnly;
        }
    }

    private boolean isNullOrEmpty(String value) {
        return value == null || value.isEmpty();
    }

    @Override
    public String toString() {
        return "ProductFlavorModel{" +
                "name='" + name + '\'' +
                ", autoUploadMap=" + autoUploadMap +
                ", autoUploadNativeDebugSymbol=" + autoUploadNativeDebugSymbol +
                ", datakitUrl='" + datakitUrl + '\'' +
                ", appId='" + appId + '\'' +
                ", env='" + env + '\'' +
                ", nativeLibPath='" + nativeLibPath + '\'' +
                ", zipPath='" + zipPath + '\'' +
                ", generateSourceZipOnly='" + generateSourceMapOnly + '\'' +
                '}';
    }
}
