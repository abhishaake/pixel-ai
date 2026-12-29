package com.av.pixel.library;

import com.av.pixel.accounts.Codes;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.ImageFlag;
import com.av.pixel.dao.LikeGenerationMap;
import com.av.pixel.dao.NotificationHistory;
import com.av.pixel.dao.PromptImage;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.VideoEffectJob;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Refusal;
import com.av.pixel.service.S3Service;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Pictures and videos of the old app. One row of generations can hold several, and each is an item of its own here. A
 * finished video has such a row too, so the video jobs are not read.
 */
@Service
@Slf4j
@AllArgsConstructor
public class OldItems {

    /** From the row and the number of the picture in it */
    private static final Pattern ID = Pattern.compile("old:([0-9a-f]{24}):(\\d{1,4})");
    private static final Pattern CURSOR = Pattern.compile("[0-9a-f]{24}");
    private static final Pattern SIZE = Pattern.compile("(\\d{1,5})x(\\d{1,5})");

    private final MongoTemplate mongoTemplate;
    private final S3Service s3Service;
    private final Codes codes;

    public static boolean isOld (String id) {
        return id != null && id.startsWith("old:");
    }

    private record Found (Generations row, PromptImage image) {
    }

    /** The items of 24 rows. @param kind video, image or null for both */
    public ItemPage list (String userCode, String kind, String before) {
        ItemPage.checkKind(kind);
        if (before != null && !CURSOR.matcher(before).matches()) {
            throw Refusal.form();
        }
        Criteria criteria = there(codes.of(userCode)).and("images.safeImage").is(true);
        if (kind != null) {
            criteria = kind.equals("video") ? criteria.and("videoEffect").is(true) : criteria.and("videoEffect").ne(true);
        }
        if (before != null) {
            criteria = criteria.and("_id").lt(new ObjectId(before));
        }
        List<Generations> rows = mongoTemplate.find(Query.query(criteria).with(Sort.by(Sort.Direction.DESC, "_id")).limit(ItemPage.SIZE + 1), Generations.class);
        List<Generations> page = rows.subList(0, Math.min(ItemPage.SIZE, rows.size()));
        Map<String, Integer> prices = prices(page);
        List<Map<String, Object>> items = page.stream()
                .flatMap(row -> images(row).stream().filter(OldItems::isShown).map(image -> view(row, image, prices))).toList();
        return new ItemPage(items, rows.size() > page.size() ? page.getLast().getId().toHexString() : null);
    }

    public Map<String, Object> read (String userCode, String id) {
        Found found = find(userCode, id);
        return view(found.row(), found.image(), prices(List.of(found.row())));
    }

    /** Also when it was public. Safe to repeat until it says that the item is not there. */
    public void delete (String userCode, String id) {
        Found found = find(userCode, id);
        Generations row = found.row();
        if (isHeld(row)) {
            throw new Refusal(HttpStatus.CONFLICT, "running", "This was only just finished. Please try again in a few minutes.");
        }
        if (shown(row) > 1) {
            deleteLikeNotes(row, List.of(found.image()));
            files(row, List.of(found.image())).forEach(s3Service::deleteFile);
            row = mongoTemplate.findAndModify(row(row), new Update().pull("images", new Document("imageId", found.image().getImageId())),
                    FindAndModifyOptions.options().returnNew(true), Generations.class);
            // None is left when the others were deleted at the same moment
            if (row == null || shown(row) > 0) {
                return;
            }
        }
        deleteRow(row);
    }

    /** Nobody else sees them from now on, and no video that is still being made gets published. The files go with {@link #deleteAll}. */
    public void hideAll (String userCode) {
        mongoTemplate.updateMulti(of(userCode), new Update().set("deleted", true).set("privateImage", true), Generations.class);
        mongoTemplate.remove(of(userCode), VideoEffectJob.class);
    }

    /** One user code, without its family. Safe to repeat. @return true when nothing is left */
    public boolean deleteAll (String userCode) {
        boolean clean = true;
        for (Generations row : mongoTemplate.find(of(userCode), Generations.class)) {
            clean &= works(userCode, () -> deleteRow(row));
        }
        mongoTemplate.remove(of(userCode), VideoEffectJob.class);
        // The old app can leave files that no row knows
        clean &= works(userCode, () -> s3Service.listFiles(prefix(userCode)).forEach(s3Service::deleteFile));
        return clean && !mongoTemplate.exists(of(userCode), Generations.class);
    }

    private static boolean works (String userCode, Runnable part) {
        try {
            part.run();
            return true;
        } catch (RuntimeException e) {
            log.error("Old items of {} could not be deleted: {}", userCode, e.getClass().getSimpleName());
            return false;
        }
    }

    /** The files go first and the row last, so an error in between leaves something that can be deleted again. */
    private void deleteRow (Generations row) {
        String id = row.getId().toHexString();
        deleteLikeNotes(row, images(row));
        Stream.concat(files(row, images(row)), own(row, Stream.of(row.getCharacterRefImageUrl()))).forEach(s3Service::deleteFile);
        mongoTemplate.remove(Query.query(Criteria.where("generationId").is(id)), LikeGenerationMap.class);
        mongoTemplate.remove(Query.query(Criteria.where("genId").is(id)), ImageFlag.class);
        mongoTemplate.remove(of(row.getUserCode()).addCriteria(Criteria.where("generationId").is(id)), VideoEffectJob.class);
        mongoTemplate.remove(row(row), Generations.class);
    }

    /**
     * "Anna liked your picture", with the address of the picture, is in the notifications of its owner. When Anna leaves, her name
     * there is only found through the picture, see Leaving.
     */
    private void deleteLikeNotes (Generations row, List<PromptImage> images) {
        images.stream().map(PromptImage::getThumbnail).filter(StringUtils::isNotBlank).forEach(address -> mongoTemplate.updateMulti(of(row.getUserCode()),
                new Update().pull("notifications", Query.query(Criteria.where("content").regex(Pattern.quote(address)))), NotificationHistory.class));
    }

    /** HoldSweep looks for the row to know that these credits were used. Without it they would go back. */
    private boolean isHeld (Generations row) {
        // A video job learns its row a moment after the row is there
        Stream<VideoEffectJob> videos = mongoTemplate.find(of(row.getUserCode()).addCriteria(Criteria.where("hold").ne(null)), VideoEffectJob.class).stream()
                .filter(job -> row.getId().toHexString().equals(job.getGenerationId())
                        || job.getReferenceImageUrl() != null && job.getReferenceImageUrl().equals(row.getCharacterRefImageUrl()));
        List<String> holds = Stream.concat(Stream.of(row).map(Generations::getHold), videos.map(VideoEffectJob::getHold)).filter(Objects::nonNull).toList();
        return !holds.isEmpty() && mongoTemplate.exists(of(row.getUserCode()).addCriteria(Criteria.where("holds.job").in(holds)), UserCredit.class);
    }

    private Found find (String userCode, String id) {
        Matcher parts = ID.matcher(String.valueOf(id));
        if (parts.matches()) {
            Generations row = mongoTemplate.findOne(Query.query(there(codes.of(userCode)).and("_id").is(new ObjectId(parts.group(1)))), Generations.class);
            int number = Integer.parseInt(parts.group(2));
            PromptImage image = row == null ? null : images(row).stream().filter(one -> isShown(one) && one.getImageId() == number).findFirst().orElse(null);
            if (image != null) {
                return new Found(row, image);
            }
        }
        throw Refusal.missing();
    }

    /** In the shape of a job, as far as the old app kept it. */
    private static Map<String, Object> view (Generations row, PromptImage image, Map<String, Integer> prices) {
        boolean isVideo = Boolean.TRUE.equals(row.getVideoEffect());
        String id = row.getId().toHexString();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("url", image.getUrl());
        String poster = image.getThumbnail() == null ? image.getUrl() : image.getThumbnail();
        // A video without a picture has its own address there, and no phone can show that as a picture
        if (!isVideo || !poster.equals(image.getUrl())) {
            result.put("poster", poster);
        }
        Matcher size = SIZE.matcher(String.valueOf(row.getResolution()));
        if (size.matches()) {
            result.put("width", Integer.parseInt(size.group(1)));
            result.put("height", Integer.parseInt(size.group(2)));
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", "old:" + id + ":" + image.getImageId());
        view.put("state", "done");
        // For a video this is the name of its effect, for a picture what somebody wrote
        view.put("title", isVideo && row.getUserPrompt() != null ? row.getUserPrompt() : isVideo ? "Your video" : "Your picture");
        view.put("kind", isVideo ? "video" : "image");
        view.put("credits", Math.round((float) prices.getOrDefault(id, 0) / images(row).size()));
        view.put("free", false);
        view.put("created", row.getCreated() == null ? row.getId().getDate().getTime() : row.getCreated().getTime());
        view.put("seen", true);
        view.put("result", result);
        return view;
    }

    /** What each row cost, by its id. */
    private Map<String, Integer> prices (List<Generations> rows) {
        Criteria paid = Criteria.where("userCode").in(rows.stream().map(Generations::getUserCode).distinct().toList())
                .and("orderType").in(OrderTypeEnum.IMAGE_GENERATION, OrderTypeEnum.VIDEO_EFFECT)
                .and("orderId").in(rows.stream().map(row -> row.getId().toHexString()).toList());
        return mongoTemplate.find(Query.query(paid), Transactions.class).stream().filter(one -> one.getCreditsInvolved() != null)
                .collect(Collectors.toMap(Transactions::getOrderId, Transactions::getCreditsInvolved, (one, same) -> one));
    }

    private Stream<String> files (Generations row, List<PromptImage> images) {
        return own(row, images.stream().flatMap(image -> Stream.of(image.getUrl(), image.getThumbnail())));
    }

    /** Refused pictures of all users share one file. So only files that carry the code of this user. */
    private Stream<String> own (Generations row, Stream<String> addresses) {
        String bucket = s3Service.getPublicUrl("");
        return addresses.filter(address -> address != null && address.startsWith(bucket + prefix(row.getUserCode())))
                .map(address -> address.substring(bucket.length())).distinct();
    }

    private static String prefix (String userCode) {
        return userCode + "_";
    }

    private static List<PromptImage> images (Generations row) {
        return row.getImages() == null ? List.of() : row.getImages();
    }

    private static long shown (Generations row) {
        return images(row).stream().filter(OldItems::isShown).count();
    }

    private static boolean isShown (PromptImage image) {
        return image.isSafeImage() && image.getUrl() != null;
    }

    private static Criteria there (Collection<String> codes) {
        return Criteria.where("userCode").in(codes).and("deleted").ne(true);
    }

    private static Query of (String userCode) {
        return Query.query(Criteria.where("userCode").is(userCode));
    }

    private static Query row (Generations row) {
        return Query.query(Criteria.where("_id").is(row.getId()));
    }
}
