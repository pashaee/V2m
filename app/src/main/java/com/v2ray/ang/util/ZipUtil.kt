package com.v2ray.ang.util

import com.v2ray.ang.AppConfig
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object ZipUtil {
    private const val BUFFER_SIZE = 4096

    /**
     * Zip the contents of a folder.
     *
     * @param folderPath The path to the folder to zip.
     * @param outputZipFilePath The path to the output zip file.
     * @return True if the operation is successful, false otherwise.
     * @throws IOException If an I/O error occurs.
     */
    @Throws(IOException::class)
    fun zipFromFolder(folderPath: String, outputZipFilePath: String): Boolean {
        val buffer = ByteArray(BUFFER_SIZE)

        try {
            if (folderPath.isEmpty() || outputZipFilePath.isEmpty()) {
                return false
            }

            val filesToCompress = ArrayList<String>()
            val directory = File(folderPath)
            if (directory.isDirectory) {
                directory.listFiles()?.forEach {
                    if (it.isFile) {
                        filesToCompress.add(it.absolutePath)
                    }
                }
            }
            if (filesToCompress.isEmpty()) {
                return false
            }

            // Write to a temp file and rename on success: a failed backup must never leave a partial zip
            // behind (ME-10), and every entry is closed as soon as it is written.
            val target = File(outputZipFilePath)
            val temp = File(outputZipFilePath + ".tmp")
            temp.delete()
            ZipOutputStream(FileOutputStream(temp)).use { zos ->
                filesToCompress.forEach { file ->
                    zos.putNextEntry(ZipEntry(File(file).name))
                    FileInputStream(file).use { inputStream ->
                        while (true) {
                            val len = inputStream.read(buffer)
                            if (len <= 0) break
                            zos.write(buffer, 0, len)
                        }
                    }
                    zos.closeEntry()
                }
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to zip folder", e)
            runCatching { File(outputZipFilePath + ".tmp").delete() }
            return false
        }
        return true
    }

    /**
     * Unzip the contents of a zip file to a folder.
     *
     * @param zipFile The zip file to unzip.
     * @param destDirectory The destination directory.
     * @return True if the operation is successful, false otherwise.
     * @throws IOException If an I/O error occurs.
     */
    @Throws(IOException::class)
    fun unzipToFolder(zipFile: File, destDirectory: String): Boolean {
        val destRoot = File(destDirectory).canonicalFile
        if (!destRoot.exists()) {
            destRoot.mkdirs()
        }
        try {
            ZipFile(zipFile).use { zip ->
                zip.entries().asSequence().forEach { entry ->
                    val target = File(destRoot, entry.name).canonicalFile
                    if (!target.path.startsWith(destRoot.path + File.separator)) {
                        // Zip Slip guard: never write outside the destination directory.
                        LogUtil.w(AppConfig.TAG, "Skipping zip entry outside destination: ${entry.name}")
                        return@forEach
                    }
                    zip.getInputStream(entry).use { input ->
                        if (!entry.isDirectory) {
                            extractFile(input, target)
                        } else {
                            target.mkdir()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to unzip file", e)
            return false
        }
        return true
    }

    /**
     * Extract a file from an input stream.
     *
     * @param inputStream The input stream to read from.
     * @param destFile The destination file (already validated by the caller).
     * @throws IOException If an I/O error occurs.
     */
    @Throws(IOException::class)
    private fun extractFile(inputStream: InputStream, destFile: File) {
        destFile.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(destFile)).use { bos ->
            val bytesIn = ByteArray(BUFFER_SIZE)
            var read: Int
            while (inputStream.read(bytesIn).also { read = it } != -1) {
                bos.write(bytesIn, 0, read)
            }
        }
    }
}