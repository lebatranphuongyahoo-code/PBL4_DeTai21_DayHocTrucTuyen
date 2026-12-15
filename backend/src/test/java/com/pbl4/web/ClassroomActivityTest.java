package com.pbl4.web;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClassroomActivityTest {
    @Test void meetingHistoryPaginatesMeetingsAndConnections() throws Exception {
        var db=new Database(Path.of("target","pages-"+UUID.randomUUID()+".db").toString());
        try{
            var auth=new AuthService(db);var rooms=new ClassroomService(db);var meetingSvc=new MeetingService(db);var activitySvc=new ActivityService(db);var adminSvc=new AdminService(db);auth.register(new AuthService.Registration("owner","Owner","Strong!23",null));var owner=TestAccounts.asTeacher(db,"owner");long id=rooms.create(owner,"Pages").id();meetingSvc.setMeeting(owner,id,true);long session=meetingSvc.history(owner,id).get(0).id();
            db.transaction(c->{try(var s=c.createStatement()){
                s.executeUpdate("UPDATE meeting_sessions SET started_at=1000,ended_at=1000000 WHERE id="+session);
                for(int i=0;i<205;i++)s.executeUpdate("INSERT INTO meeting_connections(session_id,account_id,joined_at,left_at) VALUES("+session+","+owner.id()+","+(1000+i*2000)+","+(2000+i*2000)+")");
                for(int i=0;i<55;i++)s.executeUpdate("INSERT INTO meeting_sessions(classroom_id,started_at,ended_at) VALUES("+id+",1000,2000)");
            }return null;});
            var history=meetingSvc.history(owner,id);assertEquals(50,history.size());var older=meetingSvc.history(owner,id,history.get(49).id());assertEquals(6,older.size());assertEquals(session,older.get(5).id());assertEquals(200,older.get(5).connections().size());
        }finally{db.close();}
    }
    @Test void chatPersistsPaginatesAndRejectsClosedOrUnauthorizedSenders() throws Exception {
        String path=Path.of("target","chat-"+UUID.randomUUID()+".db").toString();long id,last;
        var db=new Database(path);
        try {
            var auth=new AuthService(db);var rooms=new ClassroomService(db);var meetingSvc=new MeetingService(db);var activitySvc=new ActivityService(db);var adminSvc=new AdminService(db);
            for(String name:java.util.List.of("owner","member","outsider"))auth.register(new AuthService.Registration(name,name,"Strong!23",null));
            var owner=TestAccounts.asTeacher(db,"owner");var member=db.findAccount("member");var outsider=db.findAccount("outsider");
            id=rooms.create(owner,"Chat class").id();rooms.add(owner,id,"member");
            assertThrows(AuthService.Failure.class,()->meetingSvc.postMessage(member,id,"closed"));
            meetingSvc.setMeeting(owner,id,true);
            assertThrows(AuthService.Failure.class,()->meetingSvc.postMessage(outsider,id,"no access"));
            assertThrows(AuthService.Failure.class,()->meetingSvc.postMessage(member,id," "));
            assertThrows(AuthService.Failure.class,()->meetingSvc.postMessage(member,id,"x".repeat(501)));
            for(int i=0;i<55;i++)meetingSvc.postMessage(member,id,"Message "+i);
            var recent=meetingSvc.messages(member,id,Long.MAX_VALUE);
            assertEquals(50,recent.size());assertEquals("Message 5",recent.get(0).text());assertEquals("Message 54",recent.get(49).text());
            last=recent.get(49).id();var older=meetingSvc.messages(member,id,recent.get(0).id());
            assertEquals(5,older.size());assertEquals("Message 0",older.get(0).text());
            long other=rooms.create(owner,"Other class").id();assertTrue(meetingSvc.messages(owner,other,Long.MAX_VALUE).isEmpty());
            assertThrows(AuthService.Failure.class,()->meetingSvc.messages(outsider,id,Long.MAX_VALUE));
            rooms.remove(owner,id,member.id());assertThrows(AuthService.Failure.class,()->meetingSvc.messages(member,id,Long.MAX_VALUE));
        } finally {db.close();}
        var reopened=new Database(path);
        try {var rooms=new ClassroomService(reopened);var meetingSvc=new MeetingService(reopened);var activitySvc=new ActivityService(reopened);var adminSvc=new AdminService(reopened);assertEquals(last,meetingSvc.messages(reopened.findAccount("owner"),id,Long.MAX_VALUE).get(49).id());}
        finally {reopened.close();}
    }

    @Test void activitiesKeepTeacherAndStudentActionsSeparate() throws Exception {
        var db=new Database(Path.of("target","activities-"+UUID.randomUUID()+".db").toString());
        try {
            var auth=new AuthService(db);var rooms=new ClassroomService(db);var meetingSvc=new MeetingService(db);var activitySvc=new ActivityService(db);var adminSvc=new AdminService(db);
            for(String name:java.util.List.of("teacher","student","outside"))auth.register(new AuthService.Registration(name,name,"Strong!23",null));
            var teacher=TestAccounts.asTeacher(db,"teacher");var student=db.findAccount("student");var outside=db.findAccount("outside");
            long id=rooms.create(teacher,"Activity class").id();rooms.add(teacher,id,"student");
            var activity=activitySvc.createActivity(teacher,id,"Bài đọc","Giải thích ý chính trong 500 từ.");
            assertEquals(0,activitySvc.activities(teacher,id).getFirst().submissionCount());
            assertThrows(AuthService.Failure.class,()->activitySvc.createActivity(student,id,"Cấm","Không được tạo."));
            assertThrows(AuthService.Failure.class,()->activitySvc.activities(outside,id));
            var submission=activitySvc.submitActivity(student,id,activity.id(),"Câu trả lời đầu tiên");
            assertEquals(student.id(),submission.accountId());
            assertThrows(AuthService.Failure.class,()->activitySvc.reviewActivity(student,id,activity.id(),student.id(),8,"Tự chấm"));
            var reviewed=activitySvc.reviewActivity(teacher,id,activity.id(),student.id(),8,"Lập luận rõ ràng.");
            assertEquals(8,reviewed.score());assertEquals("Lập luận rõ ràng.",reviewed.feedback());
            assertTrue(reviewed.reviewHistory().isEmpty());
            var updatedReview=activitySvc.reviewActivity(teacher,id,activity.id(),student.id(),9,"Đã bổ sung dẫn chứng.");
            assertEquals(9,updatedReview.score());assertEquals(1,updatedReview.reviewHistory().size());
            assertEquals(8,updatedReview.reviewHistory().getFirst().score());
            assertEquals("Lập luận rõ ràng.",updatedReview.reviewHistory().getFirst().feedback());
            var resubmitted=activitySvc.submitActivity(student,id,activity.id(),"Câu trả lời đã sửa");
            assertEquals("Câu trả lời đã sửa",resubmitted.answer());assertNull(resubmitted.score());assertNull(resubmitted.feedback());
            assertEquals(1,resubmitted.submissionHistory().size());
            assertEquals("Câu trả lời đầu tiên",resubmitted.submissionHistory().getFirst().answer());
            assertEquals(9,resubmitted.submissionHistory().getFirst().score());
            assertEquals("Đã bổ sung dẫn chứng.",resubmitted.submissionHistory().getFirst().feedback());
            assertEquals(1,activitySvc.activitySubmissions(teacher,id,activity.id()).size());
            assertEquals(1,activitySvc.activitySubmissions(teacher,id,activity.id()).getFirst().submissionHistory().size());
            assertThrows(AuthService.Failure.class,()->activitySvc.createActivity(teacher,id,"Quá hạn","Nội dung",System.currentTimeMillis()-1000));
            var timed=activitySvc.createActivity(teacher,id,"Có hạn","Nội dung",System.currentTimeMillis()+60_000);
            assertNotNull(timed.dueAt());
            db.transaction(c->{try(var s=c.prepareStatement("UPDATE class_activities SET due_at=? WHERE id=?")){s.setLong(1,System.currentTimeMillis()-1000);s.setLong(2,timed.id());s.executeUpdate();}return null;});
            var deadlineFailure=assertThrows(AuthService.Failure.class,()->activitySvc.submitActivity(student,id,timed.id(),"Nộp trễ"));
            assertEquals(409,deadlineFailure.status);
            rooms.remove(teacher,id,student.id());
            assertThrows(AuthService.Failure.class,()->activitySvc.submitActivity(student,id,activity.id(),"Không còn quyền"));
        } finally { db.close(); }
    }

}
