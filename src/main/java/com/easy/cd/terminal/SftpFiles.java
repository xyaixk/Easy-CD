package com.easy.cd.terminal;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

@Slf4j
final class SftpFiles extends TerminalFiles {
    private final ChannelSftp sftp;

    SftpFiles(Session session) throws Exception {
        sftp = (ChannelSftp) session.openChannel("sftp");
        try {
            sftp.connect(10000);
        } catch (Exception e) {
            sftp.disconnect();
            throw e;
        }
    }

    // JSch 的查询、传输和重命名 API 默认展开 glob；mkdir 接受原始路径。
    static String literal(String path) {
        return path.replace("*", "\\*").replace("?", "\\?");
    }

    private static Entry entry(String name, SftpATTRS attr) {
        String type = attr.isDir() ? "directory" : attr.isReg() ? "file" : "other";
        return new Entry(name, type, attr.getSize(), Integer.toUnsignedLong(attr.getMTime()) * 1000);
    }

    @Override String home() throws Exception {
        return sftp.getHome();
    }

    @Override List<Entry> list(String dir) throws Exception {
        List<Entry> result = new ArrayList<>();
        if (!sftp.stat(literal(dir)).isDir()) throw new Failure(400, "目标不是目录");
        sftp.ls(literal(dir), item -> {
            String name = item.getFilename();
            if (!".".equals(name) && !"..".equals(name)) result.add(entry(name, item.getAttrs()));
            return result.size() > MAX_ENTRIES ? ChannelSftp.LsEntrySelector.BREAK : ChannelSftp.LsEntrySelector.CONTINUE;
        });
        if (result.size() > MAX_ENTRIES) throw new Failure(422, "目录超过 5000 项，请直接输入子目录路径");
        return result;
    }

    @Override Entry stat(String path) throws Exception {
        try {
            return entry(path.substring(path.lastIndexOf('/') + 1), sftp.lstat(literal(path)));
        } catch (SftpException e) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return null;
            throw e;
        }
    }

    @Override void mkdir(String path) throws Exception {
        sftp.mkdir(path);
    }

    @Override void read(String path, OutputStream out, long size) throws Exception {
        try (InputStream in = sftp.get(literal(path))) {
            copy(in, out, size);
        }
    }

    @Override void write(String path, InputStream in, long size) throws Exception {
        try (OutputStream out = sftp.put(literal(path))) {
            // 服务器 umask 可能允许其他用户读取，写入首字节前限制临时文件权限。
            sftp.chmod(0600, literal(path));
            copy(in, out, size);
        }
    }

    private boolean posixRename() {
        return "1".equals(sftp.getExtension("posix-rename@openssh.com"));
    }

    @Override void checkPublish(boolean replace) {
        if (replace && !posixRename()) {
            throw new Failure(422, "SFTP 服务端不支持 POSIX rename，不能原子覆盖已有文件");
        }
        // JSch 在支持 POSIX rename 时会自动使用它，无法强制选择 v3 的禁止覆盖语义。
        if (!replace && posixRename() && !"1".equals(sftp.getExtension("hardlink@openssh.com"))) {
            throw new Failure(422, "SFTP 服务端缺少 hardlink 扩展，无法保证新建文件不覆盖同名目标");
        }
    }

    private SftpATTRS metadata(String path) throws SftpException {
        SftpATTRS attr = sftp.lstat(literal(path));
        int required = SftpATTRS.SSH_FILEXFER_ATTR_UIDGID | SftpATTRS.SSH_FILEXFER_ATTR_PERMISSIONS;
        if (!attr.isReg() || (attr.getFlags() & required) != required || (attr.getPermissions() & 07000) != 0) {
            throw metadataFailure();
        }
        return attr;
    }

    private void preserveAccess(String temp, String path) {
        try {
            SftpATTRS target = metadata(path);
            SftpATTRS staged = metadata(temp);
            if (target.getUId() != staged.getUId() || target.getGId() != staged.getGId()) throw metadataFailure();
            sftp.chmod(target.getPermissions() & 0777, literal(temp));
            SftpATTRS updated = metadata(temp);
            if (target.getPermissions() != updated.getPermissions() || target.getUId() != updated.getUId()
                    || target.getGId() != updated.getGId()) throw metadataFailure();
        } catch (SftpException e) {
            throw metadataFailure();
        }
    }

    @Override void publish(String temp, String path, boolean replace) throws Exception {
        if (replace) {
            preserveAccess(temp, path);
            sftp.rename(literal(temp), literal(path));
            return;
        }
        try {
            if (!posixRename()) {
                sftp.rename(literal(temp), literal(path));
                return;
            }
            sftp.hardlink(literal(temp), literal(path));
        } catch (SftpException e) {
            if (stat(path) != null) throw conflict();
            throw e;
        }
        try {
            remove(temp);
        } catch (SftpException e) {
            log.warn("文件已保存但临时链接清理失败: {}, code={}", temp, e.id);
        }
    }

    @Override void remove(String temp) throws SftpException {
        try {
            sftp.rm(literal(temp));
        } catch (SftpException e) {
            if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e;
        }
    }

    @Override public void close() {
        sftp.disconnect();
    }
}
