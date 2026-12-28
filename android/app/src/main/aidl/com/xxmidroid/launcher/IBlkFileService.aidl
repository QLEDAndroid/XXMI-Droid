package com.xxmidroid.launcher;

interface IBlkFileService {
    byte[] readBlockSlice(String path, long offset, int length);
    String statFile(String path);
    String sha256File(String path);
    String writeFileAtomic(String targetPath, String stagedPath, String expectedSha256);
    boolean deleteFile(String path);
    int getUid();
    void destroy();
}
