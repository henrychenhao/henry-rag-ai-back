package com.henry.rag.utils;

import com.aliyun.oss.ClientException;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.GetObjectRequest;
import com.aliyun.oss.model.OSSObject;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.concurrent.TimeUnit;

@Data
@AllArgsConstructor
@Slf4j
public class AliOssUtil {

    private String endpoint;
    private String accessKeyId;
    private String accessKeySecret;
    private String bucketName;

    /**
     * 文件上传
     *
     * @param bytes
     * @param objectName
     * @return
     */
    public String upload(byte[] bytes, String objectName) {

        // 创建OSSClient实例。
        OSS ossClient = new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret);

        try {
            // 创建PutObject请求。
            ossClient.putObject(bucketName, objectName, new ByteArrayInputStream(bytes));
        } catch (OSSException oe) {
            System.out.println("Caught an OSSException, which means your request made it to OSS, "
                    + "but was rejected with an error response for some reason.");
            System.out.println("Error Message:" + oe.getErrorMessage());
            System.out.println("Error Code:" + oe.getErrorCode());
            System.out.println("Request ID:" + oe.getRequestId());
            System.out.println("Host ID:" + oe.getHostId());
        } catch (ClientException ce) {
            System.out.println("Caught an ClientException, which means the client encountered "
                    + "a serious internal problem while trying to communicate with OSS, "
                    + "such as not being able to access the network.");
            System.out.println("Error Message:" + ce.getMessage());
        } finally {
            if (ossClient != null) {
                ossClient.shutdown();
            }
        }

        //文件访问路径规则 https://BucketName.Endpoint/ObjectName
        StringBuilder stringBuilder = new StringBuilder("https://");
        stringBuilder
                .append(bucketName)
                .append(".")
                .append(endpoint)
                .append("/")
                .append(objectName);

        log.info("文件上传到:{}", stringBuilder.toString());

        return stringBuilder.toString();
    }



    /**
     * 删除文件
     */
    /**
     * @param objectName
     * @Method deleteOss
     * @Author lofxve
     * @Description 删除oss文件
     * @Date 2021/4/21 9:02
     * @Return boolean
     */
    public boolean deleteOss(String objectName) {
        // 创建OSSClient实例。
        OSS ossClient = new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret);
        try {
            URL url = new URL(objectName);
            String fileName = url.getPath().replaceFirst("/", "");
            // 删除文件
            ossClient.deleteObject(bucketName, fileName);
        } catch (MalformedURLException e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }finally {
            if (ossClient != null) {
                ossClient.shutdown();
            }

        }
        return true;
    }

    /**
     * 读取 OSS 文件原始字节（用于原文预览 / 下载 / 分片定位）。
     *
     * @param fileUrl ali_oss_file.url 中保存的完整访问地址
     * @return 文件字节
     */
    public byte[] downloadBytes(String fileUrl) {
        String objectName = extractObjectName(fileUrl);
        OSS ossClient = new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret);
        try (OSSObject object = ossClient.getObject(bucketName, objectName);
             InputStream in = object.getObjectContent()) {
            return in.readAllBytes();
        } catch (OSSException | ClientException oe) {
            log.error("读取 OSS 文件失败: object={}, error={}", objectName, oe.getMessage());
            throw new IllegalStateException("读取原文件失败：" + oe.getMessage(), oe);
        } catch (IOException e) {
            log.error("读取 OSS 文件流失败: object={}", objectName, e);
            throw new IllegalStateException("读取原文件失败：" + e.getMessage(), e);
        } finally {
            ossClient.shutdown();
        }
    }

    /**
     * 从 OSS 访问地址中提取 object 名（桶内相对路径）。
     */
    public static String extractObjectName(String fileUrl) {
        if (fileUrl == null || fileUrl.isBlank()) {
            return "";
        }
        try {
            String path = new URL(fileUrl).getPath();
            return path != null && path.startsWith("/") ? path.substring(1) : path;
        } catch (MalformedURLException e) {
            int idx = fileUrl.indexOf(".aliyuncs.com/");
            return idx >= 0 ? fileUrl.substring(idx + ".aliyuncs.com/".length()) : fileUrl;
        }
    }

    /**
     * 下载文件
     */

    public void download(String objectName) {
        OSS ossClient = new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret);
        // 填写Object下载到本地的完整路径。
        // 修改点1：构造完整文件路径
        String dirPath = "D:\\fileOSS";
        String filePath = dirPath + File.separator + objectName.replace("/", "_");


        try {
            File dir = new File(dirPath);
            if (!dir.exists()) {
                dir.mkdirs();
            }

            // 修改点3：使用正确的文件路径
            ossClient.getObject(new GetObjectRequest(bucketName, objectName), new File(filePath));

        } catch (OSSException oe) {
            System.out.println("Caught an OSSException, which means your request made it to OSS, "
                    + "but was rejected with an error response for some reason.");
            System.out.println("Error Message:" + oe.getErrorMessage());
            System.out.println("Error Code:" + oe.getErrorCode());
            System.out.println("Request ID:" + oe.getRequestId());
            System.out.println("Host ID:" + oe.getHostId());
        } catch (ClientException ce) {
            System.out.println("Caught an ClientException, which means the client encountered "
                    + "a serious internal problem while trying to communicate with OSS, "
                    + "such as not being able to access the network.");
            System.out.println("Error Message:" + ce.getMessage());
        } finally {
            if (ossClient != null) {
                ossClient.shutdown();
            }
        }
    }




}
