package app.rustmfa.android.vault;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * A test provider that misreports its size: every document claims {@link #DECLARED_SIZE} bytes and serves
 * {@link #SERVED_SIZE} through a pipe, so the reader cannot learn the real length from the file descriptor either.
 * Java, not Kotlin: it runs in the test package's own process, which has no Kotlin runtime.
 */
public final class UnderstatingProvider extends ContentProvider {
    static final long DECLARED_SIZE = 10;
    static final int SERVED_SIZE = 4096;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        // the size column alone: the reader asks for nothing else
        MatrixCursor cursor = new MatrixCursor(new String[] {OpenableColumns.SIZE});
        cursor.addRow(new Object[] {DECLARED_SIZE});
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
        ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            throw new java.io.FileNotFoundException("no pipe");
        }
        ParcelFileDescriptor write = pipe[1];
        new Thread(() -> {
            byte[] bytes = new byte[SERVED_SIZE];
            Arrays.fill(bytes, (byte) 'a');
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(write)) {
                out.write(bytes);
            } catch (IOException e) {
                // the reader stopped at its cap and closed the pipe
            }
        }).start();
        return pipe[0];
    }

    @Override
    public String getType(Uri uri) {
        return "application/json";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
